package org.nova

/**
 * Small, deterministic text checks used by chat generation and voice commands.
 *
 * These helpers contain no Android dependencies, so they can be tested on the JVM.
 */
internal object TextHeuristics {

fun isCodeRequestText(text: String?): Boolean {
    if (text.isNullOrBlank()) return false
    return Regex("(?i)\\b(write|generate|create|make|build|give me)\\b[^.]{0,40}\\b(code|program|script|function|class|snippet|app)\\b|\\bcode\\s+(for|to)\\b").containsMatchIn(text)
}

fun looksLikeCompleteCode(answer: String): Boolean {
    val fences = Regex("\\x60{3}").findAll(answer).count()
    if (fences < 2 || fences % 2 != 0) return false
    val blocks = Regex("(?s)\\x60{3}[\\w+#.-]*\\s*(.*?)\\x60{3}").findAll(answer).map { it.groupValues[1].trim() }.toList()
    if (blocks.isEmpty()) return false
    val code = blocks.joinToString("\\n")
    if (code.length < 30) return false
    if (Regex("(?i)(rest of (the )?code|implementation omitted|insert code here|your code here|\\.\\.\\.)").containsMatchIn(code)) return false
    return true
}

fun editDistance(a: String, b: String): Int {
    if (a == b) return 0
    if (Math.abs(a.length - b.length) > 2) return 3
    val dp = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
        var prev = dp[0]
        dp[0] = i
        for (j in 1..b.length) {
            val tmp = dp[j]
            dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1,
                prev + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = tmp
        }
    }
    return dp[b.length]
}

fun isDegenerateReply(t: String): Boolean {
    val s = t.trim().removeSuffix("\u23F9").trim()
    if (s.isEmpty()) return true
    if (s.split(Regex("\\s+")).filter { it.isNotBlank() }.size <= 2) return true
    // the same line (or bullet) 3+ times = the model is in a loop
    val counts = HashMap<String, Int>()
    for (raw in s.lines()) {
        val line = raw.trim().removePrefix("* ").removePrefix("- ").trim()
        if (line.length >= 15) {
            // v6.1.0: numbers normalized so 'published in 1948 /
            // 1951 / 1952 ...' counts as one repeated line
            val key = Regex("\\d+").replace(line, "#")
            val c = (counts[key] ?: 0) + 1
            counts[key] = c
            if (c >= 3) return true
        }
    }
    return false
}
}
