package com.raven.personalcleaner

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocTextTest {
    private fun zip(vararg f: Pair<String, String>): ByteArray {
        val o = ByteArrayOutputStream()
        ZipOutputStream(o).use { z -> f.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
        return o.toByteArray()
    }
    private fun read(name: String, b: ByteArray) = DocText.read(name, b.inputStream())
    private fun words(name: String, b: ByteArray) = DocText.words(read(name, b)!!).joinToString(" ")
    private val w = "xmlns:w=\"http://w\" xmlns:mc=\"http://mc\""

    @Test fun wordFileKeepsSplitWordsTogetherAndSkipsHiddenText() {
        val x = "<w:document $w><w:body><w:p><w:r><w:t>Hel</w:t></w:r><w:r><w:t>lo</w:t><w:tab/><w:t>there</w:t></w:r></w:p>" +
            "<w:p><w:r><w:delText>gone</w:delText><w:instrText>PAGE</w:instrText><w:t>Tom &amp; Sue</w:t></w:r></w:p>" +
            "<mc:AlternateContent><mc:Choice><w:t>box</w:t></mc:Choice><mc:Fallback><w:t>box</w:t></mc:Fallback></mc:AlternateContent></w:body></w:document>"
        assertEquals("Hello there Tom & Sue box", words("a.docx", zip("word/document.xml" to x)))
    }

    @Test fun excelReadsSharedTextAndNumbersInOrder() {
        val s = "<sst><si><t>Rent</t></si><si><r><t>Pow</t></r><r><t>er</t></r></si></sst>"
        val sh = "<worksheet><sheetData><row><c t=\"s\"><v>1</v></c><c><v>42.5</v></c></row><row><c t=\"s\"><v>0</v></c><c t=\"inlineStr\"><is><t>hi</t></is></c></row></sheetData></worksheet>"
        // shared text stored after the sheet must still work
        assertEquals("Power 42.5 Rent hi", words("b.xlsx", zip("xl/worksheets/sheet1.xml" to sh, "xl/sharedStrings.xml" to s)))
    }

    @Test fun slidesComeInNumberOrder() {
        fun s(t: String) = "<p:sld xmlns:p=\"p\" xmlns:a=\"a\"><a:p><a:t>$t</a:t></a:p></p:sld>"
        assertEquals("one two ten", words("c.pptx", zip("ppt/slides/slide10.xml" to s("ten"), "ppt/slides/slide1.xml" to s("one"), "ppt/slides/slide2.xml" to s("two"))))
    }

    @Test fun openDocumentWebPageAndEpub() {
        assertEquals("Hi Raven two", words("d.odt", zip("content.xml" to "<o xmlns:text=\"t\"><text:p>Hi<text:s/>Raven</text:p><text:p>two</text:p></o>")))
        assertEquals("Tom & Sue é", words("e.html", "<html><head><title>x</title></head><script>bad()</script><p>T<b>om</b> &amp; Sue</p>&#233;</html>".toByteArray()))
        assertEquals("a b", words("f.epub", zip("c1.xhtml" to "<p>a</p>", "c2.xhtml" to "<p>b</p>")))
    }

    @Test fun rtfAndOldEncodings() {
        assertEquals("Hello café — ok", words("g.rtf", "{\\rtf1{\\fonttbl{\\f0 Arial;}}{\\*\\junk no}\\f0 Hel\\b lo\\b0  caf\\'e9 \\u8212? ok\\par}".toByteArray()))
        assertEquals("café", words("h.txt", byteArrayOf('c'.code.toByte(), 'a'.code.toByte(), 'f'.code.toByte(), 0xE9.toByte())))
        assertEquals("hi", words("i.txt", byteArrayOf(-1, -2, 'h'.code.toByte(), 0, 'i'.code.toByte(), 0)))
    }

    @Test fun brokenOrUnknownFilesGiveNothing() {
        assertNull(read("a.docx", "not a zip".toByteArray()))
        assertNull(read("a.docx", zip("word/document.xml" to "<w:document $w><w:p>")))
        assertNull(read("a.doc", "old word".toByteArray()))
    }

    @Test fun tooBigIsNotHalfRead() = assertNull(read("a.txt", ByteArray(3_000_001) { 'a'.code.toByte() }))

    @Test fun outsideFilesAreNeverFetched() {
        val x = "<!DOCTYPE d [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><w:document $w><w:p><w:t>safe &e;</w:t></w:p></w:document>"
        val r = read("a.docx", zip("word/document.xml" to x))
        assertTrue(r == null || !r.contains("root"))
    }
}
