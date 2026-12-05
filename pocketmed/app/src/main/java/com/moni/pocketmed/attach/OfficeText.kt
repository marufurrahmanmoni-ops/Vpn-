package com.moni.pocketmed.attach

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * Text extraction for zip-based office formats (DOCX, XLSX, ODT, ODS) with a streaming XML parser.
 * Every zip entry is read with a hard size cap (zip-bomb protection).
 */
object OfficeText {

    private const val MAX_ENTRY_BYTES = 40L * 1024 * 1024

    fun docx(file: File): String = ZipFile(file).use { z ->
        val entry = z.getEntry("word/document.xml") ?: throw UnsupportedAttachmentException("Not a valid DOCX file")
        val xml = readCapped(z.getInputStream(entry))
        val sb = StringBuilder()
        parse(xml) { p, ev ->
            when {
                ev == XmlPullParser.START_TAG && p.name == "tab" -> sb.append('\t')
                ev == XmlPullParser.START_TAG && (p.name == "br" || p.name == "cr") -> sb.append('\n')
                ev == XmlPullParser.END_TAG && p.name == "p" -> sb.append('\n')
                ev == XmlPullParser.END_TAG && p.name == "tc" -> sb.append(" | ")
                ev == XmlPullParser.END_TAG && p.name == "tr" -> sb.append('\n')
                ev == XmlPullParser.TEXT -> sb.append(p.text)
            }
        }
        sb.toString().replace(Regex("\n{3,}"), "\n\n").trim()
    }

    fun xlsx(file: File): String = ZipFile(file).use { z ->
        val shared = mutableListOf<String>()
        z.getEntry("xl/sharedStrings.xml")?.let { e ->
            val cur = StringBuilder()
            var inSi = false
            parse(readCapped(z.getInputStream(e))) { p, ev ->
                when {
                    ev == XmlPullParser.START_TAG && p.name == "si" -> { inSi = true; cur.setLength(0) }
                    ev == XmlPullParser.END_TAG && p.name == "si" -> { inSi = false; shared += cur.toString() }
                    ev == XmlPullParser.TEXT && inSi -> cur.append(p.text)
                }
            }
        }
        val names = sheetNames(z)
        val sheets = z.entries().toList().map { it.name }
            .filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }
            .sortedBy { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        if (sheets.isEmpty()) throw UnsupportedAttachmentException("Not a valid XLSX file")
        val sb = StringBuilder()
        sheets.forEachIndexed { i, path ->
            sb.append("## Sheet: ").append(names.getOrNull(i) ?: "Sheet ${i + 1}").append('\n')
            var type: String? = null
            var ref = ""
            var inV = false
            var inIs = false
            val row = mutableListOf<String>()
            val value = StringBuilder()
            parse(readCapped(z.getInputStream(z.getEntry(path)))) { p, ev ->
                when {
                    ev == XmlPullParser.START_TAG && p.name == "row" -> row.clear()
                    ev == XmlPullParser.END_TAG && p.name == "row" -> {
                        if (row.any { it.isNotBlank() }) sb.append("| ").append(row.joinToString(" | ")).append(" |\n")
                    }
                    ev == XmlPullParser.START_TAG && p.name == "c" -> {
                        type = p.getAttributeValue(null, "t"); ref = p.getAttributeValue(null, "r") ?: ""
                        value.setLength(0)
                    }
                    ev == XmlPullParser.END_TAG && p.name == "c" -> {
                        val col = columnIndex(ref)
                        while (row.size < col) row += ""
                        val raw = value.toString()
                        row += if (type == "s") shared.getOrNull(raw.toIntOrNull() ?: -1) ?: "" else raw
                    }
                    ev == XmlPullParser.START_TAG && p.name == "v" -> inV = true
                    ev == XmlPullParser.END_TAG && p.name == "v" -> inV = false
                    ev == XmlPullParser.START_TAG && p.name == "is" -> inIs = true
                    ev == XmlPullParser.END_TAG && p.name == "is" -> inIs = false
                    ev == XmlPullParser.TEXT && (inV || inIs) -> value.append(p.text)
                }
            }
            sb.append('\n')
        }
        sb.toString().trim()
    }

    /** ODT / ODS: content.xml. Paragraphs become lines, table cells are separated by " | ". */
    fun odf(file: File): String = ZipFile(file).use { z ->
        val e = z.getEntry("content.xml") ?: throw UnsupportedAttachmentException("Not a valid OpenDocument file")
        val sb = StringBuilder()
        parse(readCapped(z.getInputStream(e))) { p, ev ->
            when {
                ev == XmlPullParser.END_TAG && (p.name == "p" || p.name == "h") -> sb.append('\n')
                ev == XmlPullParser.END_TAG && p.name == "table-cell" -> sb.append(" | ")
                ev == XmlPullParser.END_TAG && p.name == "table-row" -> sb.append('\n')
                ev == XmlPullParser.START_TAG && p.name == "tab" -> sb.append('\t')
                ev == XmlPullParser.TEXT -> sb.append(p.text)
            }
        }
        sb.toString().replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun sheetNames(z: ZipFile): List<String> {
        val e = z.getEntry("xl/workbook.xml") ?: return emptyList()
        val names = mutableListOf<String>()
        parse(readCapped(z.getInputStream(e))) { p, ev ->
            if (ev == XmlPullParser.START_TAG && p.name == "sheet") names += (p.getAttributeValue(null, "name") ?: "")
        }
        return names
    }

    /** "C12" -> 2 (zero-based column). */
    fun columnIndex(ref: String): Int {
        var n = 0
        for (ch in ref) { if (ch in 'A'..'Z') n = n * 26 + (ch - 'A' + 1) else break }
        return (n - 1).coerceAtLeast(0)
    }

    private fun readCapped(input: InputStream): ByteArray = input.use {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = it.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_ENTRY_BYTES) throw UnsupportedAttachmentException("Document is too large or malformed (possible zip bomb)")
            out.write(buf, 0, n)
        }
        out.toByteArray()
    }

    private fun parse(xml: ByteArray, onEvent: (XmlPullParser, Int) -> Unit) {
        val p = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
        p.setInput(xml.inputStream(), "UTF-8")
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            onEvent(p, ev)
            ev = p.next()
        }
    }
}
