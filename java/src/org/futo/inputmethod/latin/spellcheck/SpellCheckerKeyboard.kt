package org.futo.inputmethod.latin.spellcheck

import android.content.Context
import android.graphics.Rect
import android.view.inputmethod.EditorInfo
import org.futo.inputmethod.keyboard.Keyboard
import org.futo.inputmethod.keyboard.internal.KeyboardLayoutElement
import org.futo.inputmethod.keyboard.internal.KeyboardLayoutKind
import org.futo.inputmethod.keyboard.internal.KeyboardLayoutPage
import org.futo.inputmethod.v2keyboard.KeyboardLayoutSetV2
import org.futo.inputmethod.v2keyboard.KeyboardLayoutSetV2Params
import org.futo.inputmethod.v2keyboard.LayoutManager
import org.futo.inputmethod.v2keyboard.RegularKeyboardSize
import java.util.Locale

/**
 * Builds the keyboard the spell checker needs for key coordinates and proximity when looking up
 * suggestions. It is never shown.
 */
object SpellCheckerKeyboard {
    @JvmStatic
    fun create(context: Context, layoutName: String, locale: Locale, width: Int, height: Int): Keyboard {
        // The spell checker can run before the keyboard service has ever started
        LayoutManager.init(context)

        val layoutSet = KeyboardLayoutSetV2(
            context,
            KeyboardLayoutSetV2Params(
                computedSize = RegularKeyboardSize(width = width, height = height, padding = Rect()),
                keyboardLayoutSet = layoutName,
                locale = locale,
                editorInfo = EditorInfo(),
                numberRow = false,
                numberRowMode = 0,
                useLocalNumbers = false,
                arrowRow = false,
                alternativePeriodKey = false,
                bottomActionKey = null
            )
        )

        return layoutSet.getKeyboard(
            KeyboardLayoutElement(kind = KeyboardLayoutKind.Alphabet0, page = KeyboardLayoutPage.Base)
        )
    }
}
