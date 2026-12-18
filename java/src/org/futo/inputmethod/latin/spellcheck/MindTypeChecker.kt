package org.futo.inputmethod.latin.spellcheck

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import org.futo.inputmethod.latin.settings.Settings
import org.futo.inputmethod.latin.uix.PreferenceUtils
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Grammar fixes from the MindType tagger, for the spell checker and the suggestion bar. The model
 * files come from tools/mindtype/fetch-model.sh; without them this check stays off.
 */
object MindTypeChecker {
    private const val TAG = "MindTypeChecker"
    private const val DIR = "mindtype"
    private const val MAX_SENTENCE_CHARS = 400

    @Volatile private var tagger: MindTypeTagger? = null
    @Volatile private var prefs: SharedPreferences? = null
    private val warmUpStarted = AtomicBoolean()
    private val SENTENCE_END = Regex("""(?<=[.!?])\s+|\n+""")

    private val cache = object : LinkedHashMap<String, List<MindTypeTagger.Edit>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MindTypeTagger.Edit>>?) =
            size > 200
    }

    @JvmStatic
    fun warmUpInBackground(context: Context) {
        val appContext = context.applicationContext
        prefs = PreferenceUtils.getDefaultSharedPreferences(appContext)
        if (!isEnabled() || !warmUpStarted.compareAndSet(false, true)) return
        Thread({
            try {
                val start = System.currentTimeMillis()
                val assets = appContext.assets
                val files = assets.list(DIR)?.toSet() ?: emptySet()
                if ("tagger.onnx" !in files) {
                    Log.i(TAG, "No MindType model in this build, grammar model check is off")
                    return@Thread
                }
                fun text(name: String) = assets.open("$DIR/$name").bufferedReader(Charsets.UTF_8)
                tagger = MindTypeTagger(
                    assets.open("$DIR/tagger.onnx").use { it.readBytes() },
                    text("vocab.txt"), text("merges.txt"), text("labels.txt"), text("pairs.txt"),
                )
                Log.i(TAG, "MindType tagger ready in ${System.currentTimeMillis() - start} ms")
            } catch (t: Throwable) {
                Log.w(TAG, "MindType tagger failed to load", t)
                warmUpStarted.set(false)
            }
        }, "MindTypeWarmUp").start()
    }

    private fun isEnabled(): Boolean =
        prefs?.getBoolean(Settings.PREF_GRAMMAR_MODEL, true) ?: false

    /** Fixes for every sentence in [text], or none while the model is still loading. */
    @JvmStatic
    fun check(text: CharSequence?): List<GrammarChecker.Issue> {
        val model = tagger
        if (model == null) {
            Log.d(TAG, "Not loaded yet (warm-up started: ${warmUpStarted.get()}, enabled: ${isEnabled()})")
            return emptyList()
        }
        if (text.isNullOrEmpty() || !isEnabled()) return emptyList()
        val s = text.toString()
        val issues = ArrayList<GrammarChecker.Issue>()
        var sentenceStart = 0
        fun checkSentence(end: Int) {
            val sentence = s.substring(sentenceStart, end)
            if (sentence.isBlank() || sentence.length > MAX_SENTENCE_CHARS) return
            val edits = synchronized(cache) { cache[sentence] } ?: try {
                model.edits(sentence)
            } catch (t: Throwable) {
                Log.w(TAG, "MindType check failed", t)
                emptyList()
            }.also { synchronized(cache) { cache[sentence] = it } }
            for (e in edits) {
                issues.add(GrammarChecker.Issue(sentenceStart + e.start, e.end - e.start, e.replacement))
            }
        }
        for (m in SENTENCE_END.findAll(s)) {
            checkSentence(m.range.first)
            sentenceStart = m.range.last + 1
        }
        checkSentence(s.length)
        Log.d(TAG, "${issues.size} fixes")
        return issues
    }
}
