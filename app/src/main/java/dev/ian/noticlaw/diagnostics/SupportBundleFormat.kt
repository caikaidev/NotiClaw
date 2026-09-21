package dev.ian.noticlaw.diagnostics

internal object SupportBundleFormat {
    fun csvRow(vararg values: Any?): String =
        values.joinToString(separator = ",", postfix = "\n") { value ->
            "\"${value?.toString().orEmpty().replace("\"", "\"\"")}\""
        }
}
