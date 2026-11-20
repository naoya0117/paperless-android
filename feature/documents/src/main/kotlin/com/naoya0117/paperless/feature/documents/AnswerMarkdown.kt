package com.naoya0117.paperless.feature.documents

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/**
 * One block of an answer. The model writes Markdown whether or not it is asked to, so the little of it that
 * its answers actually use is read; everything else (tables, links, images, nested lists) stays the characters
 * the model wrote, which reads as plain text rather than as broken markup.
 */
internal sealed interface AnswerBlock {
    data class Paragraph(
        val text: AnnotatedString,
    ) : AnswerBlock

    data class Heading(
        val level: Int,
        val text: AnnotatedString,
    ) : AnswerBlock

    /** A list entry; [marker] is the bullet or the number the line began with. */
    data class Item(
        val marker: String,
        val text: AnnotatedString,
    ) : AnswerBlock

    /** A fenced block, kept exactly as written: no emphasis is read inside it. */
    data class Code(
        val text: String,
    ) : AnswerBlock
}

/**
 * The blocks of [answer]. An answer still arriving ends mid-block, so an unclosed fence or paragraph is
 * returned as what has come so far rather than held back until it is complete.
 */
internal fun answerBlocks(answer: String): List<AnswerBlock> {
    val blocks = mutableListOf<AnswerBlock>()
    val paragraph = StringBuilder()
    val code = StringBuilder()
    var fenced = false

    fun endParagraph() {
        if (paragraph.isNotEmpty()) {
            blocks += AnswerBlock.Paragraph(inlineMarkdown(paragraph.toString()))
            paragraph.clear()
        }
    }

    for (line in answer.lines()) {
        if (line.trimStart().startsWith(FENCE)) {
            if (fenced) {
                blocks += AnswerBlock.Code(code.toString())
                code.clear()
            } else {
                endParagraph()
            }
            fenced = !fenced
            continue
        }
        if (fenced) {
            if (code.isNotEmpty()) code.append('\n')
            code.append(line)
            continue
        }
        val heading = HEADING.matchEntire(line)
        val bullet = BULLET.matchEntire(line)
        val numbered = NUMBERED.matchEntire(line)
        when {
            line.isBlank() -> endParagraph()
            heading != null -> {
                endParagraph()
                blocks += AnswerBlock.Heading(heading.groupValues[1].length, inlineMarkdown(heading.groupValues[2]))
            }
            bullet != null -> {
                endParagraph()
                blocks += AnswerBlock.Item(BULLET_MARKER, inlineMarkdown(bullet.groupValues[1]))
            }
            numbered != null -> {
                endParagraph()
                blocks += AnswerBlock.Item("${numbered.groupValues[1]}.", inlineMarkdown(numbered.groupValues[2]))
            }
            else -> {
                if (paragraph.isNotEmpty()) paragraph.append('\n')
                paragraph.append(line)
            }
        }
    }
    if (fenced) blocks += AnswerBlock.Code(code.toString())
    endParagraph()
    return blocks
}

/**
 * `code`, **bold** and *italic*. Underscores are left alone: `ai_enabled` is far likelier in an answer about
 * documents than emphasis written that way. A marker that is never closed — the answer may still be arriving —
 * stays the character the model wrote.
 */
internal fun inlineMarkdown(text: String): AnnotatedString =
    buildAnnotatedString {
        var at = 0
        while (at < text.length) {
            val marker = MARKERS.firstOrNull { text.startsWith(it.first, at) }
            val close = marker?.let { text.indexOf(it.first, at + it.first.length).takeIf { found -> found >= 0 } }
            if (marker == null || close == null) {
                append(text[at])
                at++
            } else {
                val inner = text.substring(at + marker.first.length, close)
                // Nothing is read inside code, so that `**` in a command stays `**`.
                val styled = if (marker.first == CODE_MARKER) AnnotatedString(inner) else inlineMarkdown(inner)
                withStyle(marker.second) { append(styled) }
                at = close + marker.first.length
            }
        }
    }

/** An answer, with the Markdown the model writes rendered rather than shown as markup. */
@Composable
internal fun AnswerText(
    answer: String,
    modifier: Modifier = Modifier,
) {
    val blocks = remember(answer) { answerBlocks(answer) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = modifier) {
        blocks.forEach { block ->
            when (block) {
                is AnswerBlock.Paragraph -> Text(block.text)
                is AnswerBlock.Heading ->
                    Text(
                        block.text,
                        style =
                            if (block.level <= SUBHEADING) {
                                MaterialTheme.typography.titleMedium
                            } else {
                                MaterialTheme.typography.titleSmall
                            },
                    )
                is AnswerBlock.Item ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(block.marker, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(block.text, Modifier.weight(1f))
                    }
                is AnswerBlock.Code ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            block.text,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
            }
        }
    }
}

private const val FENCE = "```"
private const val CODE_MARKER = "`"
private const val BULLET_MARKER = "•"

/** Headings this deep and deeper are set smaller; an answer rarely goes past two. */
private const val SUBHEADING = 2

private val HEADING = Regex("""(#{1,6})\s+(.*)""")

/** The space is what tells a bullet from emphasis: `*italic*` begins no list. */
private val BULLET = Regex("""\s*[-*+]\s+(.*)""")

private val NUMBERED = Regex("""\s*(\d{1,9})[.)]\s+(.*)""")

/** Longest first: `**` must be read as bold rather than as two empty italics. */
private val MARKERS =
    listOf(
        CODE_MARKER to SpanStyle(fontFamily = FontFamily.Monospace),
        "**" to SpanStyle(fontWeight = FontWeight.Bold),
        "*" to SpanStyle(fontStyle = FontStyle.Italic),
    )
