package org.futo.inputmethod.engine.general

import android.content.Context
import android.util.Log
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
import org.futo.inputmethod.latin.spellcheck.MindTypeChecker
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
            MindTypeChecker.warmUpInBackground(context)
            // Check text that is already in the field, such as a reopened draft. The wait gives
            // the models time to load and the editor time to report the cursor.
            scheduleCheck(START_CHECK_DELAY_MS)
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
        scheduleCheck(CHECK_DELAY_MS)
    }

    /**
     * Checks the recent text after [delayMs]. The cursor is read when the check runs, not now, so
     * the check still happens if the editor reports the cursor late, as some do after a fix.
     */
    private fun scheduleCheck(delayMs: Long) {
        checkJob?.cancel()
        if (!isEnabled()) return
        val connection = inputLogic.mConnection
        checkJob = helper.lifecycleScope.launch {
            delay(delayMs)
            if (inputLogic.mWordComposer.isComposingWord || connection.hasSelection()) return@launch
            val cursor = connection.mExpectedSelStart
            val text = connection.getTextBeforeCursor(MAX_TEXT, 0)?.toString() ?: return@launch
            if (text.isBlank()) return@launch
            val fieldStart = cursor - text.length
            val windowStart = sentenceWindowStart(text)
            val window = text.substring(windowStart)

            val issues = withContext(Dispatchers.Default) { GrammarChecker.checkAll(window) }

            if (connection.mExpectedSelStart != cursor) {
                Log.d(TAG, "Cursor moved during the check, skipped")
                return@launch
            }
            val candidates = issues
                .filter { it.mSuggestions.isNotEmpty() }
                .map { Triple(fieldStart + windowStart + it.mStart,
                    window.substring(it.mStart, it.mStart + it.mLength), it.mSuggestions[0]) }
                .filter { (start, original, replacement) ->
                    key(start, original, replacement) !in ignored
                }
                .sortedByDescending { it.first }
                .take(MAX_FIXES)
            Log.d(TAG, "Check found ${issues.size} issues, offering ${candidates.size}")
            if (candidates.isEmpty()) {
                clear()
                return@launch
            }
            show(candidates)
        }
    }

    private fun key(start: Int, original: String, replacement: String) =
        "$start|$original|$replacement"

    /** Shows the fix nearest the cursor, with the rest available from its long-press menu. */
    private fun show(candidates: List<Triple<Int, String, String>>) {
        val dismissAll = {
            for ((start, original, replacement) in candidates) ignored.add(key(start, original, replacement))
            clear()
        }
        val fixes = candidates.map { (start, original, replacement) ->
            lateinit var fix: GrammarFix
            fix = GrammarFix(
                original = original,
                replacement = replacement,
                start = start,
                apply = { apply(fix) },
                dismiss = {
                    ignored.add(key(fix.start, fix.original, fix.replacement))
                    clear()
                    scheduleCheck(0)
                },
                dismissAll = dismissAll,
            )
            fix
        }
        val primary = fixes[0].copy(others = fixes.drop(1))
        current = primary
        helper.setGrammarFix(primary)
    }

    private fun apply(fix: GrammarFix) {
        clear()
        val distance = inputLogic.mConnection.mExpectedSelStart - fix.start
        if (inputLogic.replaceTextBeforeCursor(distance, fix.original, fix.replacement)) {
            afterReplace()
            // Offer the next fix, if any. The wait lets the editor report the new cursor.
            scheduleCheck(AFTER_FIX_DELAY_MS)
        }
    }

    private fun clear() {
        if (current != null) {
            current = null
            helper.setGrammarFix(null)
        }
    }

    companion object {
        private const val TAG = "GrammarAssist"
        private const val CHECK_DELAY_MS = 400L
        private const val AFTER_FIX_DELAY_MS = 250L
        private const val START_CHECK_DELAY_MS = 1000L
        private const val MAX_FIXES = 8
        private const val WINDOW_SENTENCES = 6
        private const val MAX_TEXT = 400

        /** Start of the last few sentences, so the check stays quick and on recent text. */
        fun sentenceWindowStart(text: String): Int {
            var boundaries = 0
            var i = text.length - 1
            // Skip the sentence end the user just typed.
            while (i >= 0 && (text[i].isWhitespace() || text[i] in ".!?")) i--
            while (i > 0) {
                val ch = text[i]
                if (ch == '\n' || (ch in ".!?" && i + 1 < text.length && text[i + 1].isWhitespace())) {
                    boundaries++
                    if (boundaries == WINDOW_SENTENCES) return i + 1
                }
                i--
            }
            return 0
        }
    }
}
