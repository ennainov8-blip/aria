package id.ai.aria.system.shell

import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.Base64
import java.util.Random

/**
 * Wire protocol for the persistent Linux shell session.
 *
 * Every call is sent as one line: the command is base64 encoded and decoded with `base64 -d`,
 * then run through `eval` with stdin redirected to /dev/null so commands that read stdin get EOF
 * instead of hanging. After the command finishes the shell prints a completion marker carrying
 * the exit code. A marker that never arrives (EOF instead) means the shell itself died, for
 * example because the command ran `exit`, `exec` or tripped `set -e`.
 *
 * Kept free of Android types so the framing can be unit tested on the JVM.
 */
object PersistentProtocol {
    const val MARKER_PREFIX = "__ARIA_DONE_"
    private const val MARKER_SUFFIX = "__"
    private const val BASE64_VARIABLE = "__aria_b64"
    private const val RC_VARIABLE = "__aria_rc"
    private const val NONCE_BYTES = 8

    fun newNonce(random: Random = SecureRandom()): String {
        val bytes = ByteArray(NONCE_BYTES)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun marker(nonce: String): String = "$MARKER_PREFIX$nonce$MARKER_SUFFIX"

    fun encode(command: String, marker: String): String {
        require(marker.isNotEmpty() && marker.none { it == '\'' || it == '\n' || it == '\r' }) { "marker must be a single-quoted safe string" }
        val encoded = Base64.getEncoder().encodeToString(command.toByteArray(Charsets.UTF_8))
        val decode = "printf '%s' \"\$$BASE64_VARIABLE\" | base64 -d"
        // `sh -n` checks the syntax in a separate child shell first: shells such as dash abort a
        // non-interactive shell on an eval syntax error, which would kill the session. Commands
        // that trip `set -e` while running still end the shell, and that is reported as death.
        return "$BASE64_VARIABLE='$encoded'; " +
            "if $decode | /bin/sh -n 2>/dev/null; then eval \"\$($decode)\" </dev/null; $RC_VARIABLE=\$?; " +
            "else printf 'aria: syntax error, command not run\\n' >&2; $RC_VARIABLE=2; fi; " +
            "unset $BASE64_VARIABLE; printf '\\n%s %s\\n' '$marker' \"\$$RC_VARIABLE\"; unset $RC_VARIABLE\n"
    }
}

/**
 * Incremental scanner for the stdout of a persistent shell session.
 *
 * Consumes the merged stdout/stderr of the shell, captures at most [maxBytes] of output as a
 * head and a tail (the middle is replaced with a cut notice) and stops at the completion
 * [marker] printed by [PersistentProtocol], reading the exit code that follows it.
 */
class PersistentOutputParser(
    marker: String,
    private val maxBytes: Int = MAX_OUTPUT_BYTES,
) {
    private val markerBytes = marker.toByteArray(Charsets.US_ASCII)
    private val headLimit = maxBytes / 2
    private val head = ByteArrayOutputStream()
    private val tail = ByteRing(headLimit)
    private val pending = ByteArrayOutputStream()
    private var total = 0L
    private var scanning = true

    var finished = false
        private set

    var exitCode: Int? = null
        private set

    @Synchronized
    fun feed(data: ByteArray, offset: Int = 0, length: Int = data.size) {
        if (finished || length <= 0) return
        pending.write(data, offset, length)
        if (scanning) {
            val bytes = pending.toByteArray()
            val index = indexOf(bytes, markerBytes)
            if (index >= 0) {
                val end = if (index > 0 && bytes[index - 1] == '\n'.code.toByte()) index - 1 else index
                commit(bytes, 0, end)
                pending.reset()
                val after = index + markerBytes.size
                if (after < bytes.size) pending.write(bytes, after, bytes.size - after)
                scanning = false
                parseExitCode()
            } else {
                val keep = markerBytes.size - 1
                val commitLength = bytes.size - keep
                if (commitLength > 0) {
                    commit(bytes, 0, commitLength)
                    pending.reset()
                    pending.write(bytes, commitLength, keep)
                }
            }
        } else {
            parseExitCode()
        }
    }

    private fun parseExitCode() {
        val bytes = pending.toByteArray()
        val newline = bytes.indexOf('\n'.code.toByte())
        if (newline < 0) return
        val line = String(bytes, 0, newline, Charsets.US_ASCII).trim()
        exitCode = line.toIntOrNull()
        finished = true
        pending.reset()
    }

    private fun commit(bytes: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        total += length
        val room = headLimit - head.size()
        if (room > 0) head.write(bytes, offset, minOf(length, room))
        tail.append(bytes, offset, length)
    }

    @Synchronized
    fun text(): String {
        val bytes = head.toByteArray()
        if (total <= headLimit) return String(bytes, Charsets.UTF_8)
        if (total <= maxBytes.toLong()) {
            val needed = (total - headLimit).toInt()
            return String(bytes + tail.last(needed), Charsets.UTF_8)
        }
        val cut = total - maxBytes
        val notice = "\n… [$cut bytes cut] …\n".toByteArray(Charsets.UTF_8)
        return String(bytes + notice + tail.bytes(), Charsets.UTF_8)
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty()) return 0
        val last = haystack.size - needle.size
        outer@ for (i in 0..last) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private class ByteRing(private val capacity: Int) {
        private val data = ByteArray(capacity)
        private var start = 0
        private var size = 0

        fun append(bytes: ByteArray, offset: Int, length: Int) {
            if (length <= 0) return
            if (length >= capacity) {
                System.arraycopy(bytes, offset + length - capacity, data, 0, capacity)
                start = 0
                size = capacity
                return
            }
            val write = (start + size) % capacity
            val first = minOf(length, capacity - write)
            System.arraycopy(bytes, offset, data, write, first)
            if (first < length) System.arraycopy(bytes, offset + first, data, 0, length - first)
            if (size + length <= capacity) {
                size += length
            } else {
                start = (start + size + length - capacity) % capacity
                size = capacity
            }
        }

        fun bytes(): ByteArray = slice(size)

        fun last(count: Int): ByteArray = slice(minOf(count, size))

        private fun slice(count: Int): ByteArray {
            if (count <= 0) return ByteArray(0)
            val out = ByteArray(count)
            val from = ((start + size - count) % capacity + capacity) % capacity
            val first = minOf(count, capacity - from)
            System.arraycopy(data, from, out, 0, first)
            if (first < count) System.arraycopy(data, 0, out, first, count - first)
            return out
        }
    }

    companion object {
        const val MAX_OUTPUT_BYTES = 256 * 1024
    }
}
