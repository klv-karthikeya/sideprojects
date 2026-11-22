package com.promptstore

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.text.method.LinkMovementMethod
import android.widget.TextView
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.viewinterop.AndroidView
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.image.ImagesPlugin
import io.noties.markwon.image.file.FileSchemeHandler
import java.io.File
import java.util.UUID

// ---- Editing helpers (pure; covered by MarkdownTest) ----

/** Replace the selection with [s] and put the cursor after it. */
fun TextFieldValue.insert(s: String): TextFieldValue {
    val t = text.substring(0, selection.min) + s + text.substring(selection.max)
    return TextFieldValue(t, TextRange(selection.min + s.length))
}

// ---- Live preview: style the Markdown in place while typing, Obsidian-style ----

private val Dim = SpanStyle(color = Color(0xFF5C5C5C))
private val Accent = SpanStyle(color = Yellow)
private val CodeStyle = SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 0.9.em, color = Color(0xFFFFD866), background = Color(0xFF1C1C1C))
private val HeadingSizes = listOf(1.5.em, 1.3.em, 1.15.em)

private val HeadingRe = Regex("^(#{1,3}) +")
private val QuoteRe = Regex("^ *> ?")
private val ListRe = Regex("^ *([-*+]|\\d+\\.) +")
private val CodeRe = Regex("`[^`]+`")
private val ImageRe = Regex("!\\[[^\\]]*]\\([^)]*\\)")
private val LinkRe = Regex("(?<!!)\\[([^\\]]+)]\\(([^)]*)\\)")
private val BoldRe = Regex("\\*\\*(?!\\s)([^*]+?)(?<!\\s)\\*\\*")
private val ItalicRe = Regex("(?<![\\w*])\\*(?!\\s)([^*]+?)(?<!\\s)\\*(?!\\*)|(?<!\\w)_(?!\\s)([^_]+?)(?<!\\s)_(?!\\w)")

/**
 * The same text with Markdown styled in place: headings big and bold, **bold**, _italic_, `code`, amber list markers,
 * quotes and links, and the syntax characters dimmed. Characters are never added or removed, so offsets map 1:1.
 */
fun styleMarkdown(text: String): AnnotatedString = buildAnnotatedString {
    append(text)
    var start = 0
    var fenced = false
    for (line in text.split('\n')) {
        val end = start + line.length
        when {
            line.trimStart().startsWith("```") -> { fenced = !fenced; addStyle(Dim, start, end) }
            fenced -> addStyle(CodeStyle.copy(background = Color.Unspecified), start, end)
            else -> styleLine(line, start)
        }
        start = end + 1
    }
}

private fun AnnotatedString.Builder.styleLine(line: String, at: Int) {
    val used = BooleanArray(line.length) // characters already claimed by code, an image or a link's URL
    fun free(r: IntRange) = (r.first..r.last).none { used[it] }
    fun claim(from: Int, to: Int) = (from until to).forEach { used[it] = true }
    fun style(s: SpanStyle, from: Int, to: Int) = addStyle(s, at + from, at + to)

    HeadingRe.find(line)?.let { m ->
        val level = m.groupValues[1].length
        style(SpanStyle(fontWeight = FontWeight.Bold, fontSize = HeadingSizes[level - 1]), 0, line.length)
        style(Dim, 0, level)
    }
    QuoteRe.find(line)?.let { m ->
        style(SpanStyle(color = Color(0xFFB8B8B8), fontStyle = FontStyle.Italic), 0, line.length)
        style(Accent, 0, m.value.length)
    }
    ListRe.find(line)?.let { m -> style(Accent.copy(fontWeight = FontWeight.Bold), 0, m.value.length) }

    for (m in CodeRe.findAll(line)) {
        val (a, b) = m.range.first to m.range.last + 1
        style(CodeStyle, a + 1, b - 1); style(Dim, a, a + 1); style(Dim, b - 1, b)
        claim(a, b)
    }
    for (m in ImageRe.findAll(line)) if (free(m.range)) {
        style(Dim, m.range.first, m.range.last + 1)
        claim(m.range.first, m.range.last + 1)
    }
    for (m in LinkRe.findAll(line)) if (free(m.range)) {
        val label = m.groups[1]!!.range
        style(Dim, m.range.first, label.first)
        style(Accent, label.first, label.last + 1)
        style(Dim, label.last + 1, m.range.last + 1)
        claim(label.last + 1, m.range.last + 1)
    }
    fun pair(re: Regex, mark: Int, s: SpanStyle) {
        for (m in re.findAll(line)) if (free(m.range)) {
            val (a, b) = m.range.first to m.range.last + 1
            style(s, a + mark, b - mark); style(Dim, a, a + mark); style(Dim, b - mark, b)
        }
    }
    pair(BoldRe, 2, SpanStyle(fontWeight = FontWeight.Bold))
    pair(ItalicRe, 1, SpanStyle(fontStyle = FontStyle.Italic))
}

/** Plain-text teaser for a note card: images dropped, link labels kept, Markdown symbols stripped. */
fun plainPreview(md: String): String = md
    .replace(ImageRe, "")
    .replace(LinkRe, "$1")
    .replace(Regex("(?m)^ *(#{1,6} +|> ?|```.*$)"), "")
    .replace(Regex("\\*\\*|`|(?<!\\w)_|_(?!\\w)"), "")
    .replace(Regex("\\n{2,}"), "\n")
    .trim()

// ---- Images ----

/**
 * Copy a picked image into app storage, shrunk so its longest side is at most [maxPx].
 * Returns the saved file's absolute path, or null if the image couldn't be read. Call off the main thread.
 */
// ponytail: images of deleted prompts stay on disk (undo needs them); add a sweep of unreferenced files if storage matters.
fun importImage(ctx: Context, uri: Uri, maxPx: Int): String? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    // with inJustDecodeBounds, decodeStream always returns null; the size lands in `bounds`
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
    val decoded = ctx.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: return null
    val scale = maxPx.toFloat() / maxOf(decoded.width, decoded.height)
    // camera photos are stored sideways with an EXIF rotation tag; BitmapFactory ignores it, so apply it here
    val degrees = ctx.contentResolver.openInputStream(uri)?.use { 
        when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    } ?: 0
    val m = Matrix().apply { if (scale < 1f) postScale(scale, scale); postRotate(degrees.toFloat()) }
    val bmp = if (m.isIdentity) decoded else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
    val file = File(ctx.filesDir, "images").apply { mkdirs() }.resolve("${UUID.randomUUID()}.jpg")
    file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
    return file.absolutePath
}

// ---- Preview ----

@Composable
fun MarkdownView(md: String, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val markwon = remember {
        Markwon.builder(ctx)
            .usePlugin(ImagesPlugin.create { it.addSchemeHandler(FileSchemeHandler.create()) }) // file:// (our picked images) + http(s)
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureTheme(b: MarkwonTheme.Builder) {
                    b.linkColor(Yellow.toArgb())
                        .blockQuoteColor(Yellow.toArgb())
                        .codeBackgroundColor(0xFF1A1A1A.toInt())
                        .codeBlockBackgroundColor(0xFF121212.toInt())
                        .codeTextColor(0xFFFFD54A.toInt())
                        .codeBlockTextColor(0xFFE0E0E0.toInt())
                        .listItemColor(Yellow.toArgb())
                        .headingBreakHeight(0)
                        .thematicBreakColor(0x33FFFFFF)
                }
            })
            .build()
    }
    AndroidView(
        factory = {
            TextView(it).apply {
                setTextColor(android.graphics.Color.WHITE)
                textSize = 16f
                setLineSpacing(0f, 1.25f)
                movementMethod = LinkMovementMethod.getInstance()
            }
        },
        update = { markwon.setMarkdown(it, md) },
        modifier = modifier.verticalScroll(rememberScrollState()),
    )
}
