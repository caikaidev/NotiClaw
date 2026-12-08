package dev.ian.noticlaw.ai.local

internal object ConstrainedDecodingPolicy {
    /**
     * Minimal-DFA regex for the four-line classification output.
     *
     * Avoids large bounded character quantifiers (such as `{1,120}` / `{1,200}`) that expand
     * LLGuidance's lexer/parser state machine and can trigger `Stop: ParserTooComplex`;
     * overall length is already bounded by `ConversationConfig.maxOutputToken`.
     */
    const val ANALYSIS_RESPONSE_REGEX: String =
        "PRIORITY: (HIGH|NORMAL|LOW)\n" +
            "SUMMARY: [^\n]+\n" +
            "CONFIDENCE: (0(\\.[0-9]+)?|1(\\.0+)?)\n" +
            "REASON: [^\n]+"

    private val CONSTRAINED_DECODING_ERROR_MARKERS = listOf(
        "parser error",
        "doesn't satisfy the grammar",
        "failed to commit token",
        "parsertoocomplex",
        "lexertoocomplex",
        "forced bytes",
        "llguidance",
        "response_format",
        "responseformat",
        "constrained decoding",
        "constraint provider",
        "</grammar>"
    )

    fun isUsableConstrainedAnalysisOutput(
        response: String,
        responseParser: ModelResponseParser = ModelResponseParser()
    ): Boolean = runCatching {
        responseParser.parse(response)
    }.isSuccess

    fun isConstrainedDecodingFailure(throwable: Throwable): Boolean {
        val visited = HashSet<Throwable>()
        val queue = ArrayDeque<Throwable>()
        queue.addLast(throwable)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!visited.add(current)) {
                continue
            }
            val message = current.message?.lowercase().orEmpty()
            if (CONSTRAINED_DECODING_ERROR_MARKERS.any(message::contains)) {
                return true
            }
            current.cause?.let(queue::addLast)
            current.suppressed.forEach(queue::addLast)
        }
        return false
    }

    fun formatDiagnostics(
        mode: String,
        channels: Map<String, String>,
        chunkCount: Int,
        tokensBefore: Int?,
        tokensAfter: Int?,
        templateTail: String?,
        constrainedNote: String?
    ): String = buildString {
        append("mode=").append(mode)
        append(" tokens=").append(tokensBefore ?: "?").append("->").append(tokensAfter ?: "?")
        append(" chunks=").append(chunkCount)
        if (channels.isEmpty()) {
            append(" channels=none")
        } else {
            append(" channels={")
            channels.entries.joinTo(this, separator = ", ") { (k, v) ->
                "$k(len=${v.length}):\"${compactPreview(v, 120)}\""
            }
            append("}")
        }
        if (constrainedNote != null) {
            append(" constrained=").append(constrainedNote)
        }
        templateTail?.let { tail ->
            append(" tplTail=\"").append(tail).append("\"")
        }
    }

    fun compactPreview(text: String, maxChars: Int): String =
        text.replace("\r", "\\r")
            .replace("\n", "\\n")
            .take(maxChars)
}
