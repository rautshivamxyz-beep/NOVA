package org.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextHeuristicsTest {

    @Test
    fun identifiesDirectCodeRequests() {
        assertTrue(TextHeuristics.isCodeRequestText("Write a Python function for sorting numbers"))
        assertTrue(TextHeuristics.isCodeRequestText("Give me code to validate an email address"))
    }

    @Test
    fun doesNotTreatOrdinaryQuestionsAsCodeRequests() {
        assertFalse(TextHeuristics.isCodeRequestText("Explain how photosynthesis works"))
        assertFalse(TextHeuristics.isCodeRequestText(null))
        assertFalse(TextHeuristics.isCodeRequestText("   "))
    }

    @Test
    fun acceptsACompleteFencedCodeBlock() {
        val answer = """
            ```python
            def add(left, right):
                result = left + right
                return result
            ```
        """.trimIndent()

        assertTrue(TextHeuristics.looksLikeCompleteCode(answer))
    }

    @Test
    fun rejectsMissingOrPlaceholderCodeBlocks() {
        assertFalse(TextHeuristics.looksLikeCompleteCode("Here is the solution without a code fence."))
        assertFalse(TextHeuristics.looksLikeCompleteCode("```python\nprint('short')\n```"))
        assertFalse(TextHeuristics.looksLikeCompleteCode(
            "```python\ndef run():\n    # implementation omitted\n    pass\n```"
        ))
    }

    @Test
    fun computesCappedEditDistanceForCommandMatching() {
        assertEquals(0, TextHeuristics.editDistance("torch", "torch"))
        assertEquals(1, TextHeuristics.editDistance("flah", "flash"))
        assertEquals(3, TextHeuristics.editDistance("bluetooth", "on"))
    }

    @Test
    fun detectsEmptyVeryShortAndRepeatedReplies() {
        assertTrue(TextHeuristics.isDegenerateReply(""))
        assertTrue(TextHeuristics.isDegenerateReply("Just two"))
        val repeated = "This is the same generated line repeated here.\n".repeat(3)
        assertTrue(TextHeuristics.isDegenerateReply(repeated))
    }

    @Test
    fun keepsNormalMultiLineReplies() {
        val answer = "First, identify the problem.\nThen compare the available solutions.\nFinally, test the result."
        assertFalse(TextHeuristics.isDegenerateReply(answer))
    }
}
