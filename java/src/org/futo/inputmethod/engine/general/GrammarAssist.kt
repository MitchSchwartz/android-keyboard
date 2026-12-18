package org.futo.inputmethod.engine.general

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.futo.inputmethod.engine.IMEHelper
import org.futo.inputmethod.latin.inputlogic.InputLogic
import org.futo.inputmethod.latin.settings.Settings
import org.futo.inputmethod.latin.spellcheck.ConfusableChecker
import org.futo.inputmethod.latin.spellcheck.GrammarChecker
import org.futo.inputmethod.latin.spellcheck.HarperNative
import org.futo.inputmethod.latin.uix.GrammarFix
import org.futo.inputmethod.latin.uix.PreferenceUtils

/**
 * Checks the sentence the user just finished and offers a fix in the suggestion bar. Unlike the
 * system spell checker, this works in every app, because it only needs the text the keyboard
 * can already read.
 */
class GrammarAssist(
    private val helper: IMEHelper,
    private val inputLogic: InputLogic,
    private val afterReplace: () -> Unit,
) {
    private val context: Context get() = helper.context
    private var checkJob: Job? = null
    private var current: GrammarFix? = null
    // Fixes the user dismissed in this text field, so they are not offered again.
    private val ignored = HashSet<String>()

    private fun isEnabled(): Boolean {
        val values = Settings.getInstance().current
        val attributes = values.mInputAttributes
        if (!GrammarChecker.supportsLocale(values.mLocale)) return false
        if (attributes.mIsPasswordField || attributes.mIsUriField || attributes.mIsEmailField
            || attributes.mIsCodeField) return false
        return PreferenceUtils.getDefaultSharedPreferences(context)
            .getBoolean(Settings.PREF_GRAMMAR_SUGGESTIONS, true)
    }

    fun onStartInput() {
        ignored.clear()
        clear()
        if (isEnabled()) {
            HarperNative.warmUpInBackground()
            ConfusableChecker.warmUpInBackground(context)
        }
    }

    fun onFinishInput() {
        checkJob?.cancel()
        clear()
    }

    /** Called after every key or suggestion event. */
    fun onEvent() {
        checkJob?.cancel()
        val connection = inputLogic.mConnection
        val cursor = connection.mExpectedSelStart
        val fix = current
        if (fix != null && (cursor < fix.start + fix.original.length || connection.hasSelection())) {
            // The user deleted back into the flagged word or moved away from it.
            clear()
        }
        if (inputLogic.mWordComposer.isComposingWord || connection.hasSelection()) return
        val last = connection.getTextBeforeCursor(1, 0)
        if (last.isNullOrEmpty()) return
        val ch = last[0]
        if (!(Character.isWhitespace(ch) || ch == '.' || ch == ',' || ch == '!' || ch == '?'
                    || ch == ';' || ch == ':')) return
        if (!isEnabled()) return

        checkJob = helper.lifecycleScope.launch {
            delay(CHECK_DELAY_MS)
            val text = connection.getTextBeforeCursor(MAX_TEXT, 0)?.toString() ?: return@launch
            if (connection.mExpectedSelStart != cursor || text.isBlank()) return@launch
            val fieldStart = cursor - text.length
            val windowStart = sentenceWindowStart(text)
            val window = text.substring(windowStart)

            val issues = withContext(Dispatchers.Default) { GrammarChecker.checkAll(window) }

            if (connection.mExpectedSelStart != cursor) return@launch
            val issue = issues
                .filter { it.mSuggestions.isNotEmpty() }
                .map { Triple(fieldStart + windowStart + it.mStart,
                    window.substring(it.mStart, it.mStart + it.mLength), it.mSuggestions[0]) }
                .filter { (start, original, replacement) ->
                    key(start, original, replacement) !in ignored
                }
                .maxByOrNull { it.first }
            if (issue == null) {
                clear()
                return@launch
            }
            show(issue.first, issue.second, issue.third)
        }
    }

    private fun key(start: Int, original: String, replacement: String) =
        "$start|$original|$replacement"

    private fun show(start: Int, original: String, replacement: String) {
        lateinit var fix: GrammarFix
        fix = GrammarFix(
            original = original,
            replacement = replacement,
            start = start,
            apply = { apply(fix) },
            dismiss = {
                ignored.add(key(fix.start, fix.original, fix.replacement))
                clear()
            },
        )
        current = fix
        helper.setGrammarFix(fix)
    }

    private fun apply(fix: GrammarFix) {
        clear()
        val distance = inputLogic.mConnection.mExpectedSelStart - fix.start
        if (inputLogic.replaceTextBeforeCursor(distance, fix.original, fix.replacement)) {
            afterReplace()
            onEvent()
        }
    }

    private fun clear() {
        if (current != null) {
            current = null
            helper.setGrammarFix(null)
        }
    }

    companion object {
        private const val CHECK_DELAY_MS = 400L
        private const val MAX_TEXT = 400

        /** Start of the last two sentences, so the check stays quick and on recent text. */
        fun sentenceWindowStart(text: String): Int {
            var boundaries = 0
            var i = text.length - 1
            // Skip the sentence end the user just typed.
            while (i >= 0 && (text[i].isWhitespace() || text[i] in ".!?")) i--
            while (i > 0) {
                val ch = text[i]
                if (ch == '\n' || (ch in ".!?" && i + 1 < text.length && text[i + 1].isWhitespace())) {
                    boundaries++
                    if (boundaries == 2) return i + 1
                }
                i--
            }
            return 0
        }
    }
}
