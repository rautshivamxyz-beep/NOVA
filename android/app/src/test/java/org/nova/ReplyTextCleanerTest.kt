package org.nova

import org.junit.Assert.assertEquals
import org.junit.Test

class ReplyTextCleanerTest {

    @Test
    fun removesStandaloneFillerAndFinalAnswerLabels() {
        val cleaned = ReplyTextCleaner.cleanModelReply(
            "Certainly!\nThe final answer is: Photosynthesis uses light energy."
        )

        assertEquals("Photosynthesis uses light energy.", cleaned)
    }

    @Test
    fun stripsTheGeneralKnowledgeBannerButKeepsTheAnswer() {
        val cleaned = ReplyTextCleaner.cleanModelReply(
            "From general knowledge (not in your notes):\nWater is made of hydrogen and oxygen."
        )

        assertEquals("Water is made of hydrogen and oxygen.", cleaned)
    }

    @Test
    fun preservesNormalWordingAndParagraphs() {
        val input = "The process has three stages.\nThe final answer is important to understand."
        assertEquals(input, ReplyTextCleaner.cleanModelReply(input))
    }

    @Test
    fun keepsAQuestionThatMatchesWhatTheUserAsked() {
        val asked = "What can I gift my sister?"
        val reply = "You asked, \"What can I gift my sister?\" Here are some ideas."

        assertEquals(reply, ReplyTextCleaner.stripInventedQuestion(reply, asked))
    }

    @Test
    fun rejectsAnUnrelatedQuotedQuestion() {
        val asked = "What can I gift my sister?"
        val reply = "You asked, \"How do volcanoes form?\" Here is the explanation."

        assertEquals(
            "(no reply - tap the regenerate icon to try again)",
            ReplyTextCleaner.stripInventedQuestion(reply, asked)
        )
    }

    @Test
    fun leavesRepliesWithoutAQuotedQuestionUntouched() {
        val reply = "A volcano forms when magma reaches the surface."

        assertEquals(reply, ReplyTextCleaner.stripInventedQuestion(reply, "Explain volcanoes"))
    }
}
