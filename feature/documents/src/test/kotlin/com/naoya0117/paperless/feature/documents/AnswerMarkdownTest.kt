package com.naoya0117.paperless.feature.documents

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerMarkdownTest {
    @Test
    fun `emphasis and code are read and their markers are gone`() {
        val answer = inlineMarkdown("Total: **12,345 yen**, see *the attachment* or run `grep total`.")

        assertEquals("Total: 12,345 yen, see the attachment or run grep total.", answer.text)
        assertEquals(listOf("12,345 yen"), answer.spanned(BOLD))
        assertEquals(listOf("the attachment"), answer.spanned(ITALIC))
        assertEquals(listOf("grep total"), answer.spanned(CODE))
    }

    @Test
    fun `an underscore is a character, not emphasis`() {
        // Field names are far likelier in an answer about documents than emphasis written this way.
        val source = "The setting is ai_enabled, and _this_ is not italic."
        val answer = inlineMarkdown(source)

        assertEquals(source, answer.text)
        assertTrue(answer.spanStyles.isEmpty())
    }

    @Test
    fun `a marker the answer has not closed yet stays what the model wrote`() {
        // Halfway through the stream: holding the text back until the marker closes would make it flicker.
        val answer = inlineMarkdown("The total is **12,3")

        assertEquals("The total is **12,3", answer.text)
        assertTrue(answer.spanStyles.isEmpty())
    }

    @Test
    fun `nothing is read inside code`() {
        val answer = inlineMarkdown("Run `ls **/*.pdf` now")

        assertEquals("Run ls **/*.pdf now", answer.text)
        assertEquals(listOf("ls **/*.pdf"), answer.spanned(CODE))
        assertTrue(answer.spanned(BOLD).isEmpty())
    }

    @Test
    fun `an asterisk with space around it is multiplication, not emphasis`() {
        // Answers about invoices do arithmetic, and reading these as italics ate the asterisks with them.
        val source = "Total is 5 * 3 * 2 = 30"
        val answer = inlineMarkdown(source)

        assertEquals(source, answer.text)
        assertTrue(answer.spanStyles.isEmpty())

        // An opening marker has to hug its text too, which only the opening half of the rule can tell.
        val opening = inlineMarkdown("5 * 3* 2")
        assertEquals("5 * 3* 2", opening.text)
        assertTrue(opening.spanStyles.isEmpty())
    }

    @Test
    fun `emphasis does not pair with an asterisk inside code`() {
        val answer = inlineMarkdown("*.pdf files and `*.txt` files")

        assertEquals("*.pdf files and *.txt files", answer.text)
        assertEquals(listOf("*.txt"), answer.spanned(CODE))
        assertTrue(answer.spanned(ITALIC).isEmpty())
    }

    @Test
    fun `three asterisks are bold and italic at once`() {
        val answer = inlineMarkdown("The total is ***12,345 yen***.")

        assertEquals("The total is 12,345 yen.", answer.text)
        assertEquals(listOf("12,345 yen"), answer.spanned(BOTH))
    }

    @Test
    fun `emphasis closes on a run of its own length, so a bold inside an italic survives`() {
        val answer = inlineMarkdown("*italic and **bold** here*")

        assertEquals("italic and bold here", answer.text)
        assertEquals(listOf("italic and bold here"), answer.spanned(ITALIC))
        assertEquals(listOf("bold"), answer.spanned(BOLD))
    }

    @Test
    fun `emphasis inside emphasis is kept`() {
        val answer = inlineMarkdown("**bold and *both* here**")

        assertEquals("bold and both here", answer.text)
        assertEquals(listOf("bold and both here"), answer.spanned(BOLD))
        assertEquals(listOf("both"), answer.spanned(ITALIC))
    }

    @Test
    fun `headings, lists and paragraphs become their own blocks`() {
        val blocks =
            answerBlocks(
                """
                ## Invoices
                Two were found.

                - Contoso, April
                * Fabrikam, May
                1. the older one
                2) the newer one
                """.trimIndent(),
            )

        assertEquals(
            listOf("Invoices", "Two were found.", "Contoso, April", "Fabrikam, May", "the older one", "the newer one"),
            blocks.map { it.plainText() },
        )
        assertEquals(2, (blocks[0] as AnswerBlock.Heading).level)
        assertTrue(blocks[1] is AnswerBlock.Paragraph)
        assertEquals(listOf("•", "•", "1.", "2."), blocks.drop(2).map { (it as AnswerBlock.Item).marker })
    }

    @Test
    fun `the lines of one paragraph stay together and a blank line separates them`() {
        val blocks = answerBlocks("first\nstill first\n\nsecond")

        assertEquals(listOf("first\nstill first", "second"), blocks.map { it.plainText() })
    }

    @Test
    fun `a fenced block keeps its markup and is not emphasised`() {
        val blocks = answerBlocks("Try:\n```sh\ngrep -r **/*.pdf\n```\nThat is all.")

        assertEquals(listOf("Try:", "grep -r **/*.pdf", "That is all."), blocks.map { it.plainText() })
        assertTrue(blocks[1] is AnswerBlock.Code)
    }

    @Test
    fun `a blank first line inside a fence is part of the code`() {
        val blocks = answerBlocks("```\n\ngrep -r\n```")

        assertEquals(listOf("\ngrep -r"), blocks.map { it.plainText() })
    }

    @Test
    fun `a fence the answer has not closed yet shows what has arrived`() {
        val blocks = answerBlocks("Try:\n```\ngrep -r")

        assertEquals(listOf("Try:", "grep -r"), blocks.map { it.plainText() })
        assertTrue(blocks[1] is AnswerBlock.Code)
    }

    @Test
    fun `an answer with no markup is one paragraph`() {
        val blocks = answerBlocks("The invoice totals 12,345 yen.")

        assertEquals(listOf("The invoice totals 12,345 yen."), blocks.map { it.plainText() })
        assertTrue(blocks.single() is AnswerBlock.Paragraph)
    }

    private fun AnswerBlock.plainText(): String =
        when (this) {
            is AnswerBlock.Paragraph -> text.text
            is AnswerBlock.Heading -> text.text
            is AnswerBlock.Item -> text.text
            is AnswerBlock.Code -> text
        }

    private fun AnnotatedString.spanned(style: SpanStyle): List<String> =
        spanStyles.filter { it.item == style }.map { text.substring(it.start, it.end) }

    private companion object {
        val BOLD = SpanStyle(fontWeight = FontWeight.Bold)
        val ITALIC = SpanStyle(fontStyle = FontStyle.Italic)
        val CODE = SpanStyle(fontFamily = FontFamily.Monospace)
        val BOTH = SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)
    }
}
