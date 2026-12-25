package id.ai.aria.tools.system

import id.ai.aria.system.shell.ShellResult

/** Background reports arrive as chat messages with no tool overflow around them, so they stay compact. */
private const val REPORT_STREAM_CHARS = 4_000

/**
 * Renders a shell result for the model. Tool calls pass [clip] = [Int.MAX_VALUE] so the full output
 * (bounded by the runner) reaches [id.ai.aria.tools.ToolOutputOverflow], which keeps the head and
 * tail and saves the complete text to a file; background reports use the compact limit.
 */
internal fun ShellResult.describe(killedAfterSeconds: Long, clip: Int = REPORT_STREAM_CHARS): String = buildString {
    if (timedOut) appendLine("Killed after $killedAfterSeconds s without finishing") else appendLine("Exit code: ${exitCode ?: "unknown"}")
    if (stdout.isNotEmpty()) append("stdout:\n").appendLine(stdout.clipped(clip))
    if (stderr.isNotEmpty()) append("stderr:\n").appendLine(stderr.clipped(clip))
    if (stdout.isEmpty() && stderr.isEmpty()) appendLine("No output")
}.trimEnd()

private fun String.clipped(limit: Int): String {
    if (length <= limit) return trimEnd()
    val half = limit / 2
    return take(half) + "\n… ${length - limit} characters cut …\n" + takeLast(half).trimEnd()
}
