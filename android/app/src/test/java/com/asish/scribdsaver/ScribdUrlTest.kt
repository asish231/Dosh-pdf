package com.asish.scribdsaver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ScribdUrlTest {

    private val fixture = "https://www.scribd.com/document/852592238/New-Design-Act-2000"

    // ------------------------------------------------------------- Scribd

    @Test
    fun `parses standard document link`() {
        val p = ScribdUrl.parse(fixture)
        assertNotNull(p)
        p!!
        assertEquals(ScribdUrl.Site.SCRIBD, p.site)
        assertEquals("852592238", p.docId)
        assertEquals("New-Design-Act-2000", p.slug)
        assertEquals("https://www.scribd.com/embeds/852592238/content", p.openUrl)
        assertEquals("New-Design-Act-2000", p.baseName)
    }

    @Test
    fun `parses locale subdomain link`() {
        val p = ScribdUrl.parse("https://de.scribd.com/document/222/Report")
        assertNotNull(p)
        assertEquals("https://www.scribd.com/embeds/222/content", p!!.openUrl)
        assertEquals("Report", p.baseName)
    }

    @Test
    fun `parses link without scheme`() {
        val p = ScribdUrl.parse("scribd.com/document/523403201/Resume-Template")
        assertNotNull(p)
        assertEquals("523403201", p!!.docId)
    }

    @Test
    fun `parses legacy doc path and presentation path`() {
        assertNotNull(ScribdUrl.parse("https://www.scribd.com/doc/123456789/Title"))
        assertNotNull(ScribdUrl.parse("https://www.scribd.com/presentation/999/Slides"))
    }

    @Test
    fun `embed link parses with docId as base name`() {
        val p = ScribdUrl.parse("https://www.scribd.com/embeds/713748124/content")
        assertNotNull(p)
        assertEquals("713748124", p!!.docId)
        assertEquals("", p.slug)
        assertEquals("713748124", p.baseName)
    }

    @Test
    fun `keeps and url-encodes secret password`() {
        val p = ScribdUrl.parse("https://www.scribd.com/document/123/Title?secret_password=abc def")
        assertNotNull(p)
        assertEquals(
            "https://www.scribd.com/embeds/123/content?secret_password=abc%20def",
            p!!.openUrl
        )
        assertEquals("abc def", p.secretPassword)
    }

    // ------------------------------------------------------------- Studocu

    @Test
    fun `parses real studocu row link`() {
        val p = ScribdUrl.parse(
            "https://www.studocu.com/row/document/pakistan-international-public-school/" +
                "ecp-syllabus-for-2025/ecp-syllabus-senior-junior-assistant-test-patterns-and-composition/133957109"
        )
        assertNotNull(p)
        p!!
        assertEquals(ScribdUrl.Site.STUDOCU, p.site)
        assertEquals("133957109", p.docId)
        assertEquals("ecp-syllabus-senior-junior-assistant-test-patterns-and-composition", p.slug)
        // openUrl is the page itself, host lowercased, query dropped
        assertEquals(
            "https://www.studocu.com/row/document/pakistan-international-public-school/" +
                "ecp-syllabus-for-2025/ecp-syllabus-senior-junior-assistant-test-patterns-and-composition/133957109",
            p.openUrl
        )
    }

    @Test
    fun `parses country-code and trailing-slash studocu links`() {
        val p1 = ScribdUrl.parse("https://www.studocu.com/en-gb/document/a/b/c/42/")
        assertNotNull(p1)
        assertEquals("42", p1!!.docId)
        assertEquals("c", p1.slug)

        val p2 = ScribdUrl.parse("https://www.studocu.com/pk/document/a/b/x/42")
        assertNotNull(p2)
        assertEquals("42", p2!!.docId)
    }

    @Test
    fun `parses schemeless and non-com studocu links`() {
        val p1 = ScribdUrl.parse("studocu.com/row/document/a/b/x/42")
        assertNotNull(p1)

        val p2 = ScribdUrl.parse("https://www.studocu.vn/document/a/b/x/99")
        assertNotNull(p2)
        assertEquals("99", p2!!.docId)
        assertEquals(ScribdUrl.Site.STUDOCU, p2.site)
    }

    @Test
    fun `rejects studocu non-document pages and lookalike hosts`() {
        assertNull(ScribdUrl.parse("https://www.studocu.com/row/course/a/b/7097485"))
        assertNull(ScribdUrl.parse("https://www.studocu.com/row/quiz/accounting-notes-ta-098/6634710"))
        assertNull(ScribdUrl.parse("https://evilstudocu.com/row/document/a/b/c/42"))
        assertNull(ScribdUrl.parse("https://notstudocu.com/document/a/b/42"))
    }

    // ------------------------------------------------------------- both

    @Test
    fun `finds either site link inside shared text`() {
        val s = ScribdUrl.findInText(
            "hey check this out https://www.scribd.com/document/852592238/New-Design-Act-2000 thanks!"
        )
        assertNotNull(s)
        assertEquals("852592238", s!!.docId)

        val t = ScribdUrl.findInText("notes: https://www.studocu.com/row/document/a/b/x/42 ok")
        assertNotNull(t)
        assertEquals("42", t!!.docId)
    }

    @Test
    fun `rejects lookalike scribd hosts`() {
        assertNull(ScribdUrl.parse("https://notscribd.com/document/1/Title"))
        assertNull(ScribdUrl.parse("https://evil-scribd.com/document/1/Title"))
        assertNull(ScribdUrl.parse("https://scribd.com.evil.com/document/1/Title"))
    }

    @Test
    fun `rejects non-document and invalid links`() {
        assertNull(ScribdUrl.parse(""))
        assertNull(ScribdUrl.parse("not a url"))
        assertNull(ScribdUrl.parse("https://www.scribd.com/"))
        assertNull(ScribdUrl.parse("https://www.scribd.com/user/123456789/someone"))
        assertNull(ScribdUrl.parse("https://www.scribd.com/document/abc/Title"))
        assertNull(ScribdUrl.parse("ftp://www.scribd.com/document/1/Title"))
    }

    @Test
    fun `sanitizes file names like the desktop tool`() {
        assertEquals(
            "a_b_c_d_e_f_g_h_i_j",
            ScribdUrl.sanitizeFilename("a<b>c:d\"e/f\\g|h?i*j")
        )
        assertEquals("hidden", ScribdUrl.sanitizeFilename("  .hidden.  "))
        // Desktop tool replaces every special char with "_"; asterisks are
        // in its char class, so "***" becomes "___" (not the fallback name).
        assertEquals("___", ScribdUrl.sanitizeFilename("***"))
        assertEquals("scribd_document", ScribdUrl.sanitizeFilename("..."))
    }
}
