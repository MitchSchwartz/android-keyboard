package org.futo.inputmethod.latin.spellcheck

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.BufferedReader
import java.nio.LongBuffer

/**
 * Runs the MindType grammar tagger (https://huggingface.co/Mindscend/mindtype-tagger-v1.5,
 * Apache-2.0). The model gives each word one edit label (keep, delete, replace with a word,
 * add a word after it, change case), and the corrected sentence is fed back up to three times.
 *
 * Plain JVM code apart from ONNX Runtime, so it can be tested on a desktop.
 */
class MindTypeTagger(
    model: ByteArray,
    vocab: BufferedReader,
    merges: BufferedReader,
    labels: BufferedReader,
    pairs: BufferedReader,
    threads: Int = 2,
) : AutoCloseable {
    data class Edit(val start: Int, val end: Int, val replacement: String)

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(model, OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
    })
    private val tokenToId = HashMap<String, Int>()
    private val mergeRank = HashMap<String, Int>()
    private val labelList: List<String>
    private val plausiblePairs: Set<String>
    private val bos: Int
    private val unk: Int
    private val bpeCache = object : LinkedHashMap<String, IntArray>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, IntArray>?) = size > 2000
    }

    init {
        vocab.useLines { lines -> lines.forEachIndexed { i, t -> if (t.isNotEmpty()) tokenToId[t] = i } }
        merges.useLines { lines -> lines.forEachIndexed { i, m -> if (m.isNotEmpty()) mergeRank[m] = i } }
        labelList = labels.useLines { lines -> lines.filter { it.isNotEmpty() }.toList() }
        plausiblePairs = pairs.useLines { lines -> lines.filter { it.isNotEmpty() }.toHashSet() }
        bos = tokenToId["[BOS]"] ?: error("vocab has no [BOS]")
        unk = tokenToId["[UNK]"] ?: error("vocab has no [UNK]")
    }

    override fun close() = session.close()

    /** Returns the word-level fixes for one sentence, as positions in [sentence]. */
    fun edits(sentence: String): List<Edit> {
        val words = WORD.findAll(sentence).map { it.value }.toList()
        if (words.size < 2) return emptyList()
        var current = words
        repeat(MAX_PASSES) {
            val next = onePass(current) ?: return@repeat
            if (next == current) return@repeat
            current = next
        }
        if (current == words) return emptyList()
        return diff(sentence, words, current)
    }

    /** The corrected sentence, for testing. */
    fun correct(sentence: String): String {
        var result = sentence
        for (e in edits(sentence).sortedByDescending { it.start }) {
            result = result.substring(0, e.start) + e.replacement + result.substring(e.end)
        }
        return result
    }

    /** One run of the model. Returns null if the sentence is too long. */
    private fun onePass(words: List<String>): List<String>? {
        val ids = ArrayList<Int>()
        ids.add(bos)
        val firstToken = IntArray(words.size)
        for ((i, w) in words.withIndex()) {
            firstToken[i] = ids.size
            for (id in encode(" $w")) ids.add(id)
        }
        if (ids.size > MAX_TOKENS) return null
        val shape = longArrayOf(1, ids.size.toLong())
        val idArray = LongArray(ids.size) { ids[it].toLong() }
        val maskArray = LongArray(ids.size) { 1L }
        val labelCount = labelList.size
        val bestLabel = IntArray(words.size)
        OnnxTensor.createTensor(env, LongBuffer.wrap(idArray), shape).use { idTensor ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(maskArray), shape).use { maskTensor ->
                session.run(mapOf("ids" to idTensor, "mask" to maskTensor)).use { result ->
                    // Read the labels here: the buffer is freed when the result closes.
                    val logits = (result[0] as OnnxTensor).floatBuffer
                    for (i in words.indices) {
                        val base = firstToken[i] * labelCount
                        var best = 0
                        var bestValue = logits.get(base) + KEEP_BIAS
                        for (k in 1 until labelCount) {
                            val v = logits.get(base + k)
                            if (v > bestValue) { bestValue = v; best = k }
                        }
                        bestLabel[i] = best
                    }
                }
            }
        }
        val out = ArrayList<String>(words.size + 2)
        for ((i, w) in words.withIndex()) {
            val label = labelList[bestLabel[i]]
            if (label == "KEEP" || isProtected(w, i)) { out.add(w); continue }
            when {
                label == "DELETE" -> {}
                label == "\$CASE_CAP" -> out.add(w.substring(0, 1).uppercase() + w.substring(1))
                label == "\$CASE_LOW" -> out.add(w.lowercase())
                label == "\$CASE_UP" -> out.add(w.uppercase())
                label.startsWith("REPLACE_") -> {
                    val y = label.substring(8)
                    out.add(if (plausible(w, y)) matchCase(w, y) else w)
                }
                label.startsWith("APPEND_") -> { out.add(w); out.add(label.substring(7)) }
                else -> out.add(w)
            }
        }
        return out
    }

    /** Names, numbers, emails and links are never changed. */
    private fun isProtected(w: String, index: Int): Boolean {
        if (w.any { it.isDigit() } || w.contains('@') || w.contains('/')) return true
        // A capitalised word mid-sentence is probably a name.
        return index > 0 && w[0].isUpperCase() && w != "I" && !w.startsWith("I'")
    }

    private fun plausible(from: String, to: String): Boolean {
        val a = from.lowercase().replace('’', '\'')
        val b = to.lowercase()
        if ("$a→$b" in plausiblePairs) return true
        return levenshtein(a, b) <= maxOf(1, a.length / 3)
    }

    private fun matchCase(original: String, replacement: String): String =
        if (original[0].isUpperCase() && replacement.isNotEmpty() && replacement[0].isLowerCase())
            replacement.substring(0, 1).uppercase() + replacement.substring(1)
        else replacement

    // ---- Byte-level BPE (GPT-2 style), matching the model's tokenizer.json ----

    private fun encode(piece: String): List<Int> {
        val ids = ArrayList<Int>()
        for (m in PRETOKEN.findAll(piece)) {
            val mapped = buildString {
                for (b in m.value.toByteArray(Charsets.UTF_8)) append(BYTE_TO_CHAR[b.toInt() and 0xff])
            }
            val cached = synchronized(bpeCache) { bpeCache[mapped] }
            val result = cached ?: bpe(mapped).also { synchronized(bpeCache) { bpeCache[mapped] = it } }
            for (id in result) ids.add(id)
        }
        return ids
    }

    private fun bpe(word: String): IntArray {
        val symbols = word.map { it.toString() }.toMutableList()
        while (symbols.size > 1) {
            var bestRank = Int.MAX_VALUE
            var bestIndex = -1
            for (i in 0 until symbols.size - 1) {
                val rank = mergeRank[symbols[i] + " " + symbols[i + 1]] ?: continue
                if (rank < bestRank) { bestRank = rank; bestIndex = i }
            }
            if (bestIndex < 0) break
            val a = symbols[bestIndex]
            val b = symbols[bestIndex + 1]
            var i = 0
            val merged = ArrayList<String>(symbols.size)
            while (i < symbols.size) {
                if (i < symbols.size - 1 && symbols[i] == a && symbols[i + 1] == b) {
                    merged.add(a + b); i += 2
                } else {
                    merged.add(symbols[i]); i++
                }
            }
            symbols.clear(); symbols.addAll(merged)
        }
        return IntArray(symbols.size) { tokenToId[symbols[it]] ?: unk }
    }

    // ---- Turning the corrected word list back into edits of the original text ----

    private fun diff(sentence: String, words: List<String>, corrected: List<String>): List<Edit> {
        val spans = WORD.findAll(sentence).map { it.range.first to it.range.last + 1 }.toList()
        val a = words
        val b = corrected
        val lcs = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
            lcs[i][j] = if (a[i] == b[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
        }
        val runs = ArrayList<IntArray>()
        var i = 0
        var j = 0
        var runA = -1
        var runB = -1
        while (i < a.size || j < b.size) {
            if (i < a.size && j < b.size && a[i] == b[j]) {
                if (runA >= 0) { runs.add(intArrayOf(runA, i, runB, j)); runA = -1 }
                i++; j++
            } else {
                if (runA < 0) { runA = i; runB = j }
                if (j < b.size && (i >= a.size || lcs[i][j + 1] >= lcs[i + 1][j])) j++ else i++
            }
        }
        if (runA >= 0) runs.add(intArrayOf(runA, i, runB, j))

        val edits = ArrayList<Edit>()
        for (run in runs) {
            var (a0, a1, b0, b1) = run.toList()
            if (a0 == a1 || b0 == b1) {
                // A pure insertion or deletion: attach it to the word before (or after, at the
                // start), so every fix replaces visible text with visible text.
                if (a0 > 0 && b0 > 0) { a0--; b0-- }
                else if (a1 < a.size && b1 < b.size) { a1++; b1++ }
                else continue
            }
            edits.add(Edit(spans[a0].first, spans[a1 - 1].second, join(b.subList(b0, b1))))
        }
        return edits
    }

    companion object {
        private const val KEEP_BIAS = 2.0f
        private const val MAX_PASSES = 3
        private const val MAX_TOKENS = 160

        private val WORD = Regex("""[\p{L}\p{N}]+(?:['’][\p{L}\p{N}]+)*|[^\s\p{L}\p{N}]""")
        // The GPT-2 pre-tokenizer pattern that tokenizer.json's ByteLevel step uses.
        private val PRETOKEN =
            Regex("""'s|'t|'re|'ve|'m|'ll|'d| ?\p{L}+| ?\p{N}+| ?[^\s\p{L}\p{N}]+|\s+(?!\S)|\s+""")
        private val NO_SPACE_BEFORE = Regex("""[.,!?;:)\]'’%]""")

        private val BYTE_TO_CHAR: CharArray = CharArray(256).also { table ->
            val direct = (('!'.code..'~'.code) + ('¡'.code..'¬'.code) + ('®'.code..'ÿ'.code)).toSet()
            var extra = 0
            for (b in 0 until 256) {
                table[b] = if (b in direct) b.toChar() else (256 + extra++).toChar()
            }
        }

        fun join(words: List<String>): String = buildString {
            for (w in words) {
                if (isNotEmpty() && !NO_SPACE_BEFORE.matches(w) && !endsWith("(") && !endsWith("[")) append(' ')
                append(w)
            }
        }

        private fun levenshtein(a: String, b: String): Int {
            var prev = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val cur = IntArray(b.length + 1)
                cur[0] = i
                for (k in 1..b.length) {
                    cur[k] = minOf(prev[k] + 1, cur[k - 1] + 1, prev[k - 1] + if (a[i - 1] == b[k - 1]) 0 else 1)
                }
                prev = cur
            }
            return prev[b.length]
        }
    }
}
