package com.raven.personalcleaner

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory

/**
 * Reads the words out of Word, Excel, PowerPoint, OpenDocument, EPUB, RTF, web and text files.
 * Returns null when a file can't be fully read, so it is never called a word-for-word match by mistake.
 */
object DocText {
    private const val MAX_CHARS = 3_000_000
    private const val MAX_BYTES = 24 * 1024 * 1024

    private class TooBig : Exception()

    private val PLAIN = setOf("txt", "md", "log", "csv", "tsv", "json", "xml")
    private val WORD = setOf("docx", "docm", "dotx")
    private val EXCEL = setOf("xlsx", "xlsm")
    private val SLIDES = setOf("pptx", "pptm")
    private val OPEN = setOf("odt", "ods", "odp")
    private val HTML = setOf("html", "htm")

    fun canRead(name: String): Boolean {
        val e = Kind.ext(name)
        return e in PLAIN || e in WORD || e in EXCEL || e in SLIDES || e in OPEN || e in HTML || e == "rtf" || e == "epub"
    }

    fun read(name: String, input: InputStream): String? = try {
        val e = Kind.ext(name)
        val out = when (e) {
            in PLAIN -> decode(all(input))
            in HTML -> html(decode(all(input)))
            "rtf" -> rtf(String(all(input), Charsets.ISO_8859_1))
            in WORD -> word(unzip(input) { it == "word/document.xml" || it.matches(Regex("word/(header|footer|footnotes|endnotes)\\d*\\.xml")) })
            in EXCEL -> excel(unzip(input) { it == "xl/sharedStrings.xml" || it.matches(Regex("xl/worksheets/sheet\\d+\\.xml")) })
            in SLIDES -> slides(unzip(input) { it.matches(Regex("ppt/slides/slide\\d+\\.xml")) })
            in OPEN -> unzip(input) { it == "content.xml" }["content.xml"]?.let { xml(it, OpenDoc()) }
            "epub" -> unzip(input) { it.matches(Regex(".*\\.x?html?", RegexOption.IGNORE_CASE)) }
                .toSortedMap(byNumber).values.joinToString("\n") { html(decode(it)) }
            else -> null
        }
        if (out == null || out.length > MAX_CHARS) null else out
    } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }

    /** The words in order. Spacing and line breaks don't count, everything else does. */
    fun words(text: String): List<String> = text.split(Regex("[\\s\\u00A0\\u200B\\uFEFF]+")).filter { it.isNotEmpty() }

    // ---------- reading bytes ----------

    private fun all(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf); if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > MAX_BYTES) throw TooBig()
        }
        return out.toByteArray()
    }

    private fun unzip(input: InputStream, want: (String) -> Boolean): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        var total = 0
        ZipInputStream(input).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory || !want(e.name)) continue
                val b = all(z)
                total += b.size
                if (total > MAX_BYTES) throw TooBig()
                out[e.name] = b
            }
        }
        return out
    }

    private fun decode(b: ByteArray): String {
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16LE)
        if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16BE)
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(b)).toString()
        } catch (_: Exception) { String(b, Charset.forName("windows-1252")) }
    }

    /** slide2 before slide10 */
    private val byNumber = Comparator<String> { a, b ->
        fun n(s: String) = Regex("(\\d+)\\D*$").find(s)?.groupValues?.get(1)?.toBigInteger() ?: 0.toBigInteger()
        val c = n(a).compareTo(n(b)); if (c != 0) c else a.compareTo(b)
    }

    // ---------- office files ----------

    private abstract class Collect : DefaultHandler() {
        val sb = StringBuilder()
        override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader("")) // never fetch anything
        protected fun tag(local: String?, q: String?) = (if (local.isNullOrEmpty()) q.orEmpty() else local).substringAfter(':')
        protected fun add(ch: CharArray, s: Int, n: Int) { sb.append(ch, s, n); if (sb.length > MAX_CHARS) throw TooBig() }
    }

    private fun xml(b: ByteArray, h: Collect): String {
        SAXParserFactory.newInstance().newSAXParser().parse(InputSource(ByteArrayInputStream(b)), h)
        return h.sb.toString()
    }

    /** Word and PowerPoint: only the visible text, not deleted text or field codes. */
    private class Runs : Collect() {
        private var inText = false
        private var skip = 0
        override fun startElement(u: String?, l: String?, q: String?, a: Attributes?) {
            when (tag(l, q)) {
                "Fallback" -> skip++ // Word stores text boxes twice
                "t" -> inText = true
                "tab", "br", "cr" -> sb.append(' ')
                "noBreakHyphen" -> sb.append('-')
            }
        }
        override fun endElement(u: String?, l: String?, q: String?) {
            when (tag(l, q)) { "Fallback" -> skip--; "t" -> inText = false; "p" -> sb.append('\n') }
        }
        override fun characters(ch: CharArray, s: Int, n: Int) { if (inText && skip == 0) add(ch, s, n) }
    }

    private class OpenDoc : Collect() {
        override fun startElement(u: String?, l: String?, q: String?, a: Attributes?) {
            when (tag(l, q)) { "s", "tab", "line-break" -> sb.append(' ') }
        }
        override fun endElement(u: String?, l: String?, q: String?) { when (tag(l, q)) { "p", "h" -> sb.append('\n') } }
        override fun characters(ch: CharArray, s: Int, n: Int) = add(ch, s, n)
    }

    private fun word(z: Map<String, ByteArray>): String? {
        val main = z["word/document.xml"] ?: return null
        val rest = z.filterKeys { it != "word/document.xml" }.toSortedMap().values.map { xml(it, Runs()).trim() }.filter { it.isNotEmpty() }.distinct()
        return (listOf(xml(main, Runs())) + rest).joinToString("\n")
    }

    private fun slides(z: Map<String, ByteArray>): String? =
        if (z.isEmpty()) null else z.toSortedMap(byNumber).values.joinToString("\n") { xml(it, Runs()) }

    private class Shared : Collect() {
        val list = ArrayList<String>()
        private var inText = false
        private var phonetic = 0
        override fun startElement(u: String?, l: String?, q: String?, a: Attributes?) {
            when (tag(l, q)) { "si" -> sb.setLength(0); "t" -> inText = true; "rPh" -> phonetic++ }
        }
        override fun endElement(u: String?, l: String?, q: String?) {
            when (tag(l, q)) { "si" -> list.add(sb.toString()); "t" -> inText = false; "rPh" -> phonetic-- }
        }
        override fun characters(ch: CharArray, s: Int, n: Int) { if (inText && phonetic == 0) add(ch, s, n) }
    }

    private class Cells(val shared: List<String>) : Collect() {
        private var type = ""
        private var inside = false
        private val v = StringBuilder()
        override fun startElement(u: String?, l: String?, q: String?, a: Attributes?) {
            when (tag(l, q)) {
                "c" -> { type = a?.getValue("t").orEmpty(); v.setLength(0) }
                "v", "t" -> inside = true
            }
        }
        override fun endElement(u: String?, l: String?, q: String?) {
            when (tag(l, q)) {
                "v", "t" -> inside = false
                "c" -> {
                    val s = v.toString()
                    sb.append(if (type == "s") shared.getOrElse(s.trim().toIntOrNull() ?: -1) { "" } else s).append(' ')
                    if (sb.length > MAX_CHARS) throw TooBig()
                }
                "row" -> sb.append('\n')
            }
        }
        override fun characters(ch: CharArray, s: Int, n: Int) { if (inside) v.append(ch, s, n) }
    }

    private fun excel(z: Map<String, ByteArray>): String? {
        val sheets = z.filterKeys { it != "xl/sharedStrings.xml" }
        if (sheets.isEmpty()) return null
        val sh = Shared()
        z["xl/sharedStrings.xml"]?.let { xml(it, sh) }
        return sheets.toSortedMap(byNumber).values.joinToString("\n") { xml(it, Cells(sh.list)) }
    }

    // ---------- web pages and RTF ----------

    fun html(s: String): String {
        val noCode = s.replace(Regex("(?is)<(script|style|head)\\b.*?</\\1\\s*>"), " ").replace(Regex("(?s)<!--.*?-->"), " ")
        val spaced = noCode.replace(Regex("(?i)</?(p|div|br|li|ul|ol|tr|td|th|table|h[1-6]|section|article|header|footer|hr|blockquote)\\b[^>]*>"), "\n")
        val bare = spaced.replace(Regex("<[^>]*>"), "")
        val names = mapOf("nbsp" to " ", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "mdash" to "—", "ndash" to "–",
            "rsquo" to "’", "lsquo" to "‘", "rdquo" to "”", "ldquo" to "“", "hellip" to "…", "amp" to "&")
        return Regex("&(#x[0-9a-fA-F]{1,6}|#\\d{1,7}|\\w+);").replace(bare) { m ->
            val k = m.groupValues[1]
            val code = if (k.startsWith("#x")) k.drop(2).toIntOrNull(16) else if (k.startsWith("#")) k.drop(1).toIntOrNull() else null
            if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else names[k] ?: m.value
        }
    }

    private val RTF_SKIP = setOf("fonttbl", "colortbl", "stylesheet", "info", "pict", "object", "themedata", "listtable", "listoverridetable", "rsidtbl", "generator")

    fun rtf(s: String): String? {
        if (!s.startsWith("{\\rtf")) return null
        val out = StringBuilder()
        val stack = ArrayDeque<Boolean>()
        var skip = false
        var i = 0
        var drop = 0 // stand-in characters after \u
        val cp = Charset.forName("windows-1252")
        fun put(c: Char) { if (drop > 0) drop-- else if (!skip) out.append(c) }
        while (i < s.length) {
            when (val c = s[i]) {
                '{' -> { stack.addLast(skip); i++ }
                '}' -> { skip = stack.removeLastOrNull() ?: false; i++ }
                '\r', '\n' -> i++
                '\\' -> {
                    i++
                    if (i >= s.length) break
                    val n = s[i]
                    if (n == '\'') {
                        s.substring(i + 1, minOf(i + 3, s.length)).toIntOrNull(16)?.let { put(String(byteArrayOf(it.toByte()), cp)[0]) }
                        i += 3
                    } else if (n == '*') { skip = true; i++ }
                    else if (!n.isLetter()) { if (n == '~') put(' ') else if (n == '_') put('-') else if (n in "\\{}") put(n); i++ }
                    else {
                        var j = i
                        while (j < s.length && s[j].isLetter()) j++
                        val word = s.substring(i, j)
                        val from = j
                        if (j < s.length && s[j] == '-') j++
                        while (j < s.length && s[j].isDigit()) j++
                        val num = s.substring(from, j).toIntOrNull()
                        if (j < s.length && s[j] == ' ') j++
                        i = j
                        when (word) {
                            "par", "line", "row", "sect", "page" -> if (!skip) out.append('\n')
                            "tab", "cell" -> if (!skip) out.append(' ')
                            "emdash" -> put('—'); "endash" -> put('–')
                            "lquote" -> put('‘'); "rquote" -> put('’'); "ldblquote" -> put('“'); "rdblquote" -> put('”')
                            "u" -> if (num != null) { drop = 0; put((if (num < 0) num + 65536 else num).toChar()); drop = 1 }
                            in RTF_SKIP -> skip = true
                        }
                    }
                }
                else -> { put(c); i++ }
            }
        }
        return out.toString()
    }
}
