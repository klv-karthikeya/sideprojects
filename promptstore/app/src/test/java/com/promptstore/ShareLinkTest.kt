package com.promptstore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareLinkTest {
    private val p = Prompt(42, "Code review & more", "Review this:\n- **bugs** = 100%\n+ plus", context = "for Claude, 50/50")

    @Test fun roundTripWithContext() {
        val back = ShareLink.parse(ShareLink.build(p, withContext = true))!!
        assertEquals(p.title, back.title)
        assertEquals(p.body, back.body)
        assertEquals(p.context, back.context)
        assertEquals(0L, back.id) // incoming prompts aren't saved yet
    }

    @Test fun contextLeftOutWhenNotShared() {
        val link = ShareLink.build(p, withContext = false)
        assertEquals(false, link.contains("c="))
        assertEquals("", ShareLink.parse(link)!!.context)
    }

    @Test fun rejectsForeignOrEmptyLinks() {
        assertNull(ShareLink.parse("https://example.com/?b=x"))
        assertNull(ShareLink.parse("promptstore://p?t=only-a-title"))
        assertNull(ShareLink.parse(null))
    }

    @Test fun markdownFileRespectsContextChoice() {
        assertEquals("# Code review & more\n\n" + p.body + "\n\n---\n\n**Context:** for Claude, 50/50\n", shareMarkdown(p, withContext = true))
        assertEquals("# Code review & more\n\n" + p.body + "\n", shareMarkdown(p, withContext = false))
        // a body that already opens with a heading isn't given a second one
        assertEquals("# Own heading\nText\n", shareMarkdown(p.copy(body = "# Own heading\nText"), withContext = false))
    }

    @Test fun fileNameIsSafe() {
        assertEquals("Code review  more.md", shareFileName("Code review & more"))
        assertEquals("prompt.md", shareFileName("/../"))
    }

    @Test fun imagesAreSharedAsSiblingFiles() {
        val withImages = p.copy(
            body = "Look:\n![shot](file:///data/user/0/com.promptstore/files/images/a1.jpg)\nend",
            thumb = "/data/user/0/com.promptstore/files/images/cover.jpg",
        )
        assertEquals("# Code review & more\n\n![](cover.jpg)\n\nLook:\n![shot](a1.jpg)\nend\n", shareMarkdown(withImages, false))
        assertEquals(listOf("/data/user/0/com.promptstore/files/images/a1.jpg"), localImages(withImages.body))
        assertEquals(emptyList<String>(), localImages("![web](https://x.y/a.png)")) // web images stay as links
    }

    @Test fun onlyTickedImagesAreShared() {
        val dir = "/data/user/0/com.promptstore/files/images"
        val q = p.copy(body = "A ![](file://$dir/a.jpg) B ![](file://$dir/b.jpg)", context = "see ![](file://$dir/c.jpg)", thumb = "$dir/cover.jpg")
        assertEquals(listOf("$dir/cover.jpg", "$dir/a.jpg", "$dir/b.jpg"), shareImages(q, false))
        assertEquals(listOf("$dir/cover.jpg", "$dir/a.jpg", "$dir/b.jpg", "$dir/c.jpg"), shareImages(q, true)) // context images go with context
        assertEquals("# Code review & more\n\nA  B ![](b.jpg)\n\n---\n\n**Context:** see ![](c.jpg)\n",
            shareMarkdown(q, true, keep = setOf("$dir/b.jpg", "$dir/c.jpg")))
    }

    @Test fun exportHasDataAndOneMarkdownPerPrompt() {
        val files = exportFiles(listOf(p, p.copy(id = 7, context = "")), listOf("Empty project"))
        assertEquals(listOf("prompt-store/data.json", "prompt-store/Code review  more.md", "prompt-store/Code review  more (2).md"), files.keys.toList())
        val data = org.json.JSONObject(files.getValue("prompt-store/data.json"))
        assertEquals("Empty project", data.getJSONArray("projects").getString(0))
        assertEquals(p.body, data.getJSONArray("prompts").getJSONObject(0).getString("body"))
        assertEquals(true, files.getValue("prompt-store/Code review  more.md").contains("**Context:** for Claude"))
    }

    @Test fun importRoundTripsAnExportOntoThisPhonesImageFolder() {
        val old = "/data/user/0/com.promptstore/files/images"
        val q = p.copy(body = "A ![x](file://$old/a.jpg)", context = "c ![](file://$old/c.jpg)", thumb = "$old/cover.jpg", projects = listOf("Work"))
        val (back, projects) = parseExport(exportFiles(listOf(q), listOf("Work", "Empty")).getValue("prompt-store/data.json"), "/new/images")
        assertEquals(listOf("Work", "Empty"), projects)
        assertEquals(q.copy(body = "A ![x](file:///new/images/a.jpg)", context = "c ![](file:///new/images/c.jpg)", thumb = "/new/images/cover.jpg"), back.single())
        assertEquals(true, importableImage.matches("0b1e-uuid.jpg"))
        assertEquals(false, importableImage.matches("../../databases/prompts.db"))
    }
}
