package com.promptstore

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Deep links that carry the prompt itself, so they work on any phone with the app:
 *   promptstore://p?t=<name>&b=<text>&c=<context>
 * `c` is left out when the user chooses not to share the context.
 */
// ponytail: custom scheme, so chat apps may not make it tappable; an https App Link needs a domain we don't have.
object ShareLink {
    private const val PREFIX = "promptstore://p?"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")

    fun build(p: Prompt, withContext: Boolean): String = PREFIX + buildList {
        add("t=" + enc(p.title))
        add("b=" + enc(p.body))
        if (withContext && p.context.isNotBlank()) add("c=" + enc(p.context))
    }.joinToString("&")

    /** The shared prompt (id 0, not yet saved), or null if this isn't one of our links. */
    fun parse(link: String?): Prompt? {
        if (link == null || !link.startsWith(PREFIX)) return null
        val q = link.removePrefix(PREFIX).split('&').mapNotNull {
            val i = it.indexOf('=')
            if (i <= 0) null else it.substring(0, i) to dec(it.substring(i + 1))
        }.toMap()
        val body = q["b"]?.takeIf { it.isNotBlank() } ?: return null
        return Prompt(0, q["t"].orEmpty().ifBlank { body.lineSequence().first() }, body, context = q["c"].orEmpty())
    }
}

private val localImage = Regex("""!\[([^\]]*)]\(file://([^)\s]+)\)""")

/** Paths of the app-stored images a prompt's text points to (`![](file:///…)`). */
fun localImages(md: String): List<String> = localImage.findAll(md).map { it.groupValues[2] }.distinct().toList()

/** Every app-stored image a share could carry: cover, prompt images, and context images when context goes too. */
fun shareImages(p: Prompt, withContext: Boolean): List<String> =
    (listOfNotNull(p.thumb.ifEmpty { null }) + localImages(p.body) + if (withContext) localImages(p.context) else emptyList()).distinct()

/**
 * The .md file shared for a prompt: name as a heading, the cover image, the text, and the context at the end if the
 * user chose to include it. Images are pointed to by bare file name, because they're sent as files alongside it.
 * [keep] = the images the user ticked (null = all); the rest are dropped from the text.
 */
fun shareMarkdown(p: Prompt, withContext: Boolean, keep: Set<String>? = null): String = buildString {
    fun md(s: String) = localImage.replace(s.trim()) {
        val path = it.groupValues[2]
        if (keep == null || path in keep) "![${it.groupValues[1]}](${path.substringAfterLast('/')})" else ""
    }.trim()
    val body = md(p.body)
    if (!body.startsWith("# ")) append("# ${p.title.trim()}\n\n") // body already has a title heading? don't repeat it
    if (p.thumb.isNotEmpty() && (keep == null || p.thumb in keep)) append("![](${p.thumb.substringAfterLast('/')})\n\n")
    append(body).append('\n')
    if (withContext && p.context.isNotBlank()) append("\n---\n\n**Context:** ${md(p.context)}\n")
}

/**
 * Text files of a full export, under one folder: data.json (every field, every project, even empty ones) and one
 * readable .md per prompt, context included. Images are added next to them by the caller, so the .md links resolve.
 */
fun exportFiles(prompts: List<Prompt>, projects: List<String>): Map<String, String> {
    val files = linkedMapOf<String, String>()
    val data = JSONObject()
        .put("projects", JSONArray(projects))
        .put("prompts", JSONArray(prompts.map {
            JSONObject().put("id", it.id).put("title", it.title).put("body", it.body).put("context", it.context)
                .put("projects", JSONArray(it.projects)).put("thumb", it.thumb)
        }))
    files["$EXPORT_DIR/data.json"] = data.toString(2)
    prompts.forEach { p ->
        val base = shareFileName(p.title).removeSuffix(".md")
        val name = generateSequence(1) { it + 1 }.map { if (it == 1) "$base.md" else "$base ($it).md" }
            .first { "$EXPORT_DIR/$it" !in files }
        files["$EXPORT_DIR/$name"] = shareMarkdown(p, withContext = true)
    }
    return files
}

const val EXPORT_DIR = "prompt-store"

/** Image file names Import will accept from a zip: plain names only, so an entry can't write outside the images folder. */
val importableImage = Regex("""[\w-]+\.(jpg|jpeg|png|webp)""", RegexOption.IGNORE_CASE)

/** Prompts and projects from an export's data.json, with every image path pointed at [imagesDir], where Import puts them. */
fun parseExport(json: String, imagesDir: String): Pair<List<Prompt>, List<String>> {
    val o = JSONObject(json)
    fun strings(a: JSONArray?) = a?.let { List(it.length()) { i -> it.getString(i) } }.orEmpty()
    fun move(path: String) = if (path.isEmpty()) "" else "$imagesDir/${path.substringAfterLast('/')}"
    fun md(s: String) = localImage.replace(s) { "![${it.groupValues[1]}](file://${move(it.groupValues[2])})" }
    val arr = o.getJSONArray("prompts")
    val prompts = List(arr.length()) { arr.getJSONObject(it) }.map {
        Prompt(it.getLong("id"), it.getString("title"), md(it.getString("body")), strings(it.optJSONArray("projects")),
            md(it.optString("context")), move(it.optString("thumb")))
    }
    return prompts to strings(o.optJSONArray("projects"))
}

/** A safe file name for the shared .md file. */
fun shareFileName(title: String): String =
    title.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(60).ifEmpty { "prompt" } + ".md"
