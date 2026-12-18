package org.futo.inputmethod.latin.uix

/** A grammar fix offered in the suggestion bar for text the user already typed. */
data class GrammarFix(
    val original: String,
    val replacement: String,
    /** Position of [original] in the text field. */
    val start: Int,
    val apply: () -> Unit,
    val dismiss: () -> Unit,
    /** The other fixes waiting in the checked text, nearest the cursor first. */
    val others: List<GrammarFix> = emptyList(),
    /** Dismisses this fix and all of [others]. */
    val dismissAll: () -> Unit = dismiss,
) {
    val more: Int get() = others.size
}
