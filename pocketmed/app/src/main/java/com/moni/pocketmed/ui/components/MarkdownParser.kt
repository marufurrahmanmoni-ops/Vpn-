package com.moni.pocketmed.ui.components

/** Block-level Markdown model. Pure Kotlin so it can be unit-tested. */
sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Bullet(val items: List<String>, val ordered: Boolean) : MdBlock
    data class Code(val lang: String, val code: String) : MdBlock
    data class Table(val header: List<String>, val rows: List<List<String>>) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class Math(val tex: String) : MdBlock
    data object Rule : MdBlock
}

object MarkdownParser {

    private val ordered = Regex("^\\s*\\d+[.)]\\s+")
    private val bullet = Regex("^\\s*[-*+•]\\s+")
    private val tableSep = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")

    fun parse(src: String): List<MdBlock> {
        val lines = src.replace("\r\n", "\n").split('\n')
        val out = mutableListOf<MdBlock>()
        var i = 0
        val para = StringBuilder()
        fun flush() { if (para.isNotBlank()) out += MdBlock.Paragraph(para.toString().trim()); para.setLength(0) }

        while (i < lines.size) {
            val line = lines[i]
            val t = line.trim()
            when {
                t.startsWith("```") -> {
                    flush()
                    val lang = t.removePrefix("```").trim()
                    val code = StringBuilder()
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith("```")) { code.append(lines[i]).append('\n'); i++ }
                    out += MdBlock.Code(lang, code.toString().trimEnd())
                }
                t.startsWith("$$") -> {
                    flush()
                    val body = StringBuilder(t.removePrefix("$$"))
                    if (body.endsWith("$$") && body.length >= 2) {
                        out += MdBlock.Math(body.toString().removeSuffix("$$").trim())
                    } else {
                        i++
                        while (i < lines.size && !lines[i].trim().endsWith("$$")) { body.append('\n').append(lines[i]); i++ }
                        if (i < lines.size) body.append('\n').append(lines[i].trim().removeSuffix("$$"))
                        out += MdBlock.Math(body.toString().trim())
                    }
                }
                t.startsWith("#") && t.trimStart('#').startsWith(" ") -> {
                    flush()
                    val level = t.takeWhile { it == '#' }.length.coerceAtMost(6)
                    out += MdBlock.Heading(level, t.drop(level).trim())
                }
                t == "---" || t == "***" || t == "___" -> { flush(); out += MdBlock.Rule }
                t.startsWith("|") && i + 1 < lines.size && tableSep.matches(lines[i + 1]) -> {
                    flush()
                    val header = cells(t)
                    i += 2
                    val rows = mutableListOf<List<String>>()
                    while (i < lines.size && lines[i].trim().startsWith("|")) { rows += cells(lines[i].trim()); i++ }
                    out += MdBlock.Table(header, rows.map { r -> List(header.size) { r.getOrElse(it) { "" } } })
                    continue
                }
                bullet.containsMatchIn(line) || ordered.containsMatchIn(line) -> {
                    flush()
                    val isOrdered = ordered.containsMatchIn(line)
                    val items = mutableListOf<String>()
                    while (i < lines.size) {
                        val l = lines[i]
                        when {
                            (isOrdered && ordered.containsMatchIn(l)) || (!isOrdered && bullet.containsMatchIn(l)) ->
                                items += l.replaceFirst(if (isOrdered) ordered else bullet, "").trim()
                            l.isNotBlank() && l.startsWith("  ") && items.isNotEmpty() ->
                                items[items.lastIndex] = items.last() + "\n" + l.trim()
                            else -> break
                        }
                        i++
                    }
                    out += MdBlock.Bullet(items, isOrdered)
                    continue
                }
                t.startsWith(">") -> { flush(); out += MdBlock.Quote(t.trimStart('>').trim()) }
                t.isEmpty() -> flush()
                else -> para.append(line.trim()).append('\n')
            }
            i++
        }
        flush()
        return out
    }

    private fun cells(row: String): List<String> =
        row.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }
}
