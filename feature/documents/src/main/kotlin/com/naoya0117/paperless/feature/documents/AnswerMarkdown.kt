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
    // Lines rather than one string: a blank first line is a line, which an empty builder cannot tell apart.
    val code = mutableListOf<String>()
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
                blocks += AnswerBlock.Code(code.joinToString("\n"))
                code.clear()
            } else {
                endParagraph()
            }
            fenced = !fenced
            continue
        }
        if (fenced) {
            code += line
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
    if (fenced) blocks += AnswerBlock.Code(code.joinToString("\n"))
    endParagraph()
    return blocks
}

/**
 * `code`, ***both***, **bold** and *italic*. Underscores are left alone: `ai_enabled` is far likelier in an
 * answer about documents than emphasis written that way. A marker that is never closed — the answer may still
 * be arriving — stays the character the model wrote.
 */
internal fun inlineMarkdown(text: String): AnnotatedString =
    buildAnnotatedString {
        var at = 0
        while (at < text.length) {
            val marker = MARKERS.firstOrNull { text.startsWith(it.first, at) }
            val close = marker?.let { closingOf(text, at, it.first) }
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

/**
 * Where the emphasis or code opened at [at] closes, or `null` if it never does and the characters stay as
 * the model wrote them.
 *
 * Emphasis has to hug its text, as Markdown asks: the asterisks in `5 * 3 * 2` are multiplication, not an
 * italic 3. It closes only on a run of its own length, so that `*a **b** c*` is one italic around a bold
 * rather than an italic ending at the bold's first asterisk. And a marker inside a code span belongs to the
 * code. None of this applies to code itself, which runs to the next backtick.
 */
private fun closingOf(
    text: String,
    at: Int,
    marker: String,
): Int? {
    val from = at + marker.length
    if (marker == CODE_MARKER) return text.indexOf(CODE_MARKER, from).takeIf { it >= 0 }
    val star = marker[0]
    if (runOf(text, at, star) != marker.length) return null
    if (from >= text.length || text[from].isWhitespace()) return null
    var search = from
    while (search < text.length) {
        when {
            text[search] == CODE_CHAR -> {
                val end = text.indexOf(CODE_MARKER, search + 1)
                search = if (end < 0) search + 1 else end + 1
            }
            text[search] == star -> {
                val run = runOf(text, search, star)
                if (run == marker.length && !text[search - 1].isWhitespace()) return search
                search += run
            }
            else -> search++
        }
    }
    return null
}

/** How many [char] in a row start at [at]. */
private fun runOf(
    text: String,
    at: Int,
    char: Char,
): Int {
    var end = at
    while (end < text.length && text[end] == char) end++
    return end - at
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
private const val CODE_CHAR = '`'
private const val BULLET_MARKER = "•"

/** Headings deeper than this are set smaller; an answer rarely goes past two. */
private const val SUBHEADING = 2

private val HEADING = Regex("""(#{1,6})\s+(.*)""")

/** The space is what tells a bullet from emphasis: `*italic*` begins no list. */
private val BULLET = Regex("""\s*[-*+]\s+(.*)""")

private val NUMBERED = Regex("""\s*(\d{1,9})[.)]\s+(.*)""")

/** Longest first: `**` must be read as bold rather than as two empty italics. */
private val MARKERS =
    listOf(
        CODE_MARKER to SpanStyle(fontFamily = FontFamily.Monospace),
        "***" to SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic),
        "**" to SpanStyle(fontWeight = FontWeight.Bold),
        "*" to SpanStyle(fontStyle = FontStyle.Italic),
    )
