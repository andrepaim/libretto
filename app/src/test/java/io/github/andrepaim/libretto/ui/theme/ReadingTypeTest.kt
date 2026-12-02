package io.github.andrepaim.libretto.ui.theme

import androidx.compose.ui.text.style.LineHeightStyle
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The book's paragraphs follow each other at the line height, as `.book p { margin: 0 }` with
 * `line-height: 1.6` draws them in design/mockups/assets/libretto.css. Compose trims the leading
 * above a text's first line and below its last by default; with one Text per paragraph that put
 * the last line of a paragraph and the first of the next about 18 sp apart instead of 28.8 sp, and
 * the lit band of a paragraph's last line ran into the next paragraph's first (seen on the
 * emulator with Crocodile).
 */
class ReadingTypeTest {
    @Test fun bookTextKeepsItsLeadingAboveTheFirstLineAndBelowTheLast() {
        assertEquals(LineHeightStyle.Trim.None, ReadingType.book.lineHeightStyle?.trim)
    }
}
