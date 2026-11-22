package com.promptstore

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {
    private fun v(text: String, s: Int, e: Int = s) = TextFieldValue(text, TextRange(s, e))

    @Test fun insertReplacesSelection() {
        val r = v("hello world", 6, 11).insert("![](f.jpg)")
        assertEquals("hello ![](f.jpg)", r.text)
        assertEquals(TextRange(16), r.selection)
    }

    @Test fun livePreviewStylesHeadingAndBoldWithoutChangingText() {
        val src = "# Title\nsome **bold** and snake_case_name"
        val styled = styleMarkdown(src)
        assertEquals(src, styled.text) // 1:1, so the cursor mapping stays identity
        val bold = styled.spanStyles.filter { it.item.fontWeight == FontWeight.Bold }.map { it.start to it.end }
        assertTrue("heading line is bold", (0 to 7) in bold)
        assertTrue("inner text of **bold** is bold", (15 to 19) in bold)
        assertTrue("heading is enlarged", styled.spanStyles.any { it.start == 0 && it.end == 7 && it.item.fontSize.value > 1f })
        assertTrue("snake_case is left alone", styled.spanStyles.none { it.start >= 24 })
    }

    @Test fun plainPreviewStripsMarkdown() {
        assertEquals("Title\nsome bold and a link", plainPreview("# Title\n\n![](file:///x.jpg)\nsome **bold** and [a link](https://x.y)"))
    }
}
