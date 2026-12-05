package com.moni.pocketmed.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color

@Composable
fun MarkdownText(markdown: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface) {
    val blocks = remember(markdown) { MarkdownParser.parse(markdown) }
    val codeBg = MaterialTheme.colorScheme.surfaceContainerHigh
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEach { b ->
            when (b) {
                is MdBlock.Heading -> Text(
                    inline(b.text, codeBg), color = color,
                    style = when (b.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    },
                    fontWeight = FontWeight.SemiBold,
                )
                is MdBlock.Paragraph -> Text(inline(b.text, codeBg), color = color, style = MaterialTheme.typography.bodyLarge)
                is MdBlock.Bullet -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    b.items.forEachIndexed { i, item ->
                        Row {
                            Text(if (b.ordered) "${i + 1}." else "•", color = color,
                                modifier = Modifier.width(if (b.ordered) 26.dp else 16.dp),
                                style = MaterialTheme.typography.bodyLarge)
                            Text(inline(item, codeBg), color = color, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                is MdBlock.Code -> Text(
                    b.code,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodyMedium,
                    color = color,
                    modifier = Modifier.fillMaxWidth()
                        .background(codeBg, RoundedCornerShape(8.dp))
                        .horizontalScroll(rememberScrollState())
                        .padding(10.dp),
                )
                is MdBlock.Math -> Text(
                    b.tex, fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic, color = color,
                    modifier = Modifier.fillMaxWidth().background(codeBg, RoundedCornerShape(8.dp)).padding(10.dp),
                )
                is MdBlock.Quote -> Text(
                    inline(b.text, codeBg), color = color.copy(alpha = 0.8f), fontStyle = FontStyle.Italic,
                    modifier = Modifier.padding(start = 8.dp),
                )
                is MdBlock.Table -> MdTable(b, color, codeBg)
                MdBlock.Rule -> HorizontalDivider()
            }
        }
    }
}

@Composable
private fun MdTable(t: MdBlock.Table, color: Color, headerBg: Color) {
    val border = MaterialTheme.colorScheme.outlineVariant
    Column(
        Modifier.horizontalScroll(rememberScrollState())
            .border(1.dp, border, RoundedCornerShape(8.dp))
    ) {
        val widths = t.header.indices.map { col ->
            val maxLen = (listOf(t.header[col]) + t.rows.map { it[col] }).maxOf { it.length }
            (maxLen * 8 + 24).coerceIn(64, 240).dp
        }
        Row(Modifier.background(headerBg)) {
            t.header.forEachIndexed { i, h ->
                Text(inline(h, headerBg), fontWeight = FontWeight.SemiBold, color = color,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.width(widths[i]).padding(8.dp))
            }
        }
        t.rows.forEach { r ->
            HorizontalDivider(color = border)
            Row {
                r.forEachIndexed { i, cell ->
                    Text(inline(cell, headerBg), color = color, style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.width(widths[i]).padding(8.dp))
                }
            }
        }
    }
}

private val LINK = Regex("""^\[([^\]\n]+)]\((https?://[^\s)]+)\)""")

/** Inline formatting: **bold**, *italic* / _italic_, `code`, $math$, [links](https://…) (open in the browser). */
fun inline(text: String, codeBg: Color): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        val rest = text.substring(i)
        val link = if (rest.startsWith("[")) LINK.find(rest) else null
        when {
            link != null -> {
                val (label, url) = link.destructured
                withLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = Color(0xFF1E88E5), textDecoration = TextDecoration.Underline)))) {
                    append(label)
                }
                i += link.value.length
            }
            rest.startsWith("**") && rest.indexOf("**", 2) > 2 -> {
                val end = rest.indexOf("**", 2)
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(inline(rest.substring(2, end), codeBg)) }
                i += end + 2
            }
            rest.startsWith("`") && rest.indexOf('`', 1) > 1 -> {
                val end = rest.indexOf('`', 1)
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg)) { append(rest.substring(1, end)) }
                i += end + 1
            }
            rest.startsWith("$") && !rest.startsWith("$$") && rest.indexOf('$', 1) > 1 && !rest[1].isWhitespace() &&
                !rest[1].isDigit() -> {
                val end = rest.indexOf('$', 1)
                withStyle(SpanStyle(fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic)) { append(rest.substring(1, end)) }
                i += end + 1
            }
            (rest.startsWith("*") || rest.startsWith("_")) && rest.length > 2 && !rest[1].isWhitespace() &&
                rest.indexOf(rest[0], 1) > 1 -> {
                val end = rest.indexOf(rest[0], 1)
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(rest.substring(1, end)) }
                i += end + 1
            }
            else -> { append(text[i]); i++ }
        }
    }
}
