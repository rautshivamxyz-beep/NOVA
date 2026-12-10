package org.nova

/**
 * Cleans generated reply text before it is rendered in the chat.
 *
 * Android-specific grounding checks remain in MainActivity; this object only
 * handles deterministic text transformations and question-echo detection.
 */
internal object ReplyTextCleaner {

    fun cleanModelReply(s: String): String {
        val out = ArrayList<String>()
        for (raw in s.lines()) {
            var line = raw
            val trimmed = line.trim()

            // Remove short, standalone filler openers.
            if (out.isEmpty() && trimmed.length <= 60 &&
                Regex("(?i)^(?:sure|certainly|of course|okay|ok|alright|great|got it|here (?:is|are|'s)|based on (?:the )?(?:context|text|notes|document))[,!.:]?$")
                    .containsMatchIn(trimmed)
            ) {
                continue
            }

            // Keep the answer after a short "The final answer is:" label.
            if (Regex("(?i)^the final answer ").containsMatchIn(trimmed)) {
                val colonIndex = trimmed.indexOf(':')
                if (colonIndex >= 0) {
                    line = line.substring(line.indexOf(':') + 1).trimStart()
                } else if (trimmed.length < 90) {
                    continue
                }
            }

            // Strip the source banner unless the user explicitly asks for it.
            val sourceBanner = Regex(
                "(?i)^\\s*From general knowledge \\(not in your notes?\\)\\s*[:：]?\\s*"
            )
            if (sourceBanner.containsMatchIn(line)) {
                line = sourceBanner.replace(line, "")
                if (line.isBlank()) continue
            }

            out.add(line)
        }
        return out.joinToString("\n").trim()
    }

    fun stripInventedQuestion(reply: String, asked: String): String {
        if (asked.isBlank()) return reply
        val quotedQuestion = Regex("[\\\"\\u201c]([^\\\"\\u201d]{6,140}\\?)[\\\"\\u201d]")
            .find(reply) ?: return reply
        val inventedWords = words(quotedQuestion.groupValues[1])
        val askedWords = words(asked)
        if (inventedWords.isEmpty()) return reply

        val overlap = inventedWords.count { it in askedWords }.toDouble() / inventedWords.size
        if (overlap >= 0.5) return reply
        return "(no reply - tap the regenerate icon to try again)"
    }

    private fun words(text: String): Set<String> =
        Regex("[a-z]{3,}").findAll(text.lowercase()).map { it.value }.toSet()
}
