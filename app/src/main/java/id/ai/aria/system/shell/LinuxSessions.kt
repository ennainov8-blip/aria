package id.ai.aria.system.shell

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicReference

private const val READ_BUFFER_BYTES = 8 * 1024
private const val PROJECT_FOLDER_WARNING = "aria: project folder"

/** A [Shell] bound to one chat: every call runs in that chat's persistent Linux session. */
class LinuxSessionShell(
    private val sessions: LinuxSessions,
    private val chatId: String,
    private val initialDirectory: String? = null,
) : Shell {
    override suspend fun run(command: String, timeoutMs: Long): ShellResult =
        sessions.run(chatId, command, timeoutMs, initialDirectory)
}

/**
 * Shell prefix that moves to [directory] (a Coding chat's project folder) before the command.
 * A folder that cannot be entered only warns; the command still runs where the shell already is.
 */
fun projectCdPrefix(directory: String): String {
    val quoted = "'" + directory.replace("'", "'\\''") + "'"
    return "cd -- $quoted 2>/dev/null || printf '$PROJECT_FOLDER_WARNING %s is not reachable, staying in %s\\n' $quoted \"\$PWD\" >&2; "
}

/**
 * Registry of persistent Linux shell sessions, one per chat.
 *
 * Each session is a live PRoot + `/bin/sh` process with stdin kept open. Calls are serialized
 * per chat; different chats run in parallel on their own processes. At most [maxSessions] live
 * sessions are kept, the least recently used one is closed first, and a session idle for longer
 * than [idleTimeoutMs] is killed and created fresh on its next call. A call that exceeds its
 * timeout kills the session (a hard reset): shell state cannot survive a timeout.
 */
class LinuxSessions(
    private val startProcess: () -> Process,
    private val maxSessions: Int = MAX_SESSIONS,
    private val idleTimeoutMs: Long = IDLE_TIMEOUT_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val nonces: () -> String = PersistentProtocol::newNonce,
) {
    private val lock = Any()
    private val sessions = LinkedHashMap<String, Session>()

    /**
     * Runs [command] in [chatId]'s session. When [initialDirectory] (the chat's project folder)
     * differs from the one this session last started in, the session first moves there; the same
     * value on later calls does not undo a `cd` the command itself made.
     */
    suspend fun run(chatId: String, command: String, timeoutMs: Long, initialDirectory: String? = null): ShellResult {
        while (true) {
            val session = synchronized(lock) { acquire(chatId) }
            val result = session.mutex.withLock {
                if (!session.alive) {
                    null
                } else {
                    val directory = initialDirectory?.takeIf { it.isNotBlank() && it != session.initialDirectory }
                    val effective = if (directory == null) command else projectCdPrefix(directory) + command
                    exchange(session, effective, timeoutMs).also { result ->
                        // Only remember the folder once the cd worked, so a folder that
                        // appears later is still entered on the next call.
                        if (directory != null && PROJECT_FOLDER_WARNING !in result.stdout) {
                            session.initialDirectory = directory
                        }
                    }
                }
            }
            if (result != null) return result
        }
    }

    fun closeAll() {
        synchronized(lock) {
            sessions.values.forEach { it.close() }
            sessions.clear()
        }
    }

    private fun acquire(chatId: String): Session {
        val now = clock()
        evictIdle(now)
        sessions[chatId]?.let { existing ->
            if (existing.alive) {
                existing.lastUsedAt = now
                return existing
            }
            sessions.remove(chatId)
            existing.close()
        }
        val session = Session(chatId, startProcess(), now)
        while (sessions.size >= maxSessions) {
            val stale = sessions.values.minByOrNull { it.lastUsedAt } ?: break
            stale.close()
            sessions.remove(stale.chatId)
        }
        sessions[chatId] = session
        return session
    }

    private fun evictIdle(now: Long) {
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (now - entry.value.lastUsedAt > idleTimeoutMs) {
                entry.value.close()
                iterator.remove()
            }
        }
    }

    private fun discard(session: Session) {
        synchronized(lock) {
            if (sessions[session.chatId] === session) sessions.remove(session.chatId)
        }
        session.close()
    }

    private suspend fun exchange(session: Session, command: String, timeoutMs: Long): ShellResult {
        val marker = PersistentProtocol.marker(nonces())
        val parser = PersistentOutputParser(marker)
        val turn = Turn(parser)
        session.active.set(turn)
        try {
            try {
                session.writer.write(PersistentProtocol.encode(command, marker).toByteArray(Charsets.UTF_8))
                session.writer.flush()
            } catch (e: IOException) {
                session.active.set(null)
                val output = parser.text()
                discard(session)
                return ShellResult(exitCode = null, stdout = output, stderr = SESSION_ENDED_MESSAGE)
            }
            val finished = withTimeoutOrNull(timeoutMs) { turn.done.await() }
            session.active.set(null)
            if (finished == null) {
                val output = parser.text()
                discard(session)
                return ShellResult(exitCode = null, stdout = output, stderr = TIMED_OUT_MESSAGE, timedOut = true)
            }
            if (parser.finished && parser.exitCode != null) {
                session.lastUsedAt = clock()
                return ShellResult(exitCode = parser.exitCode, stdout = parser.text(), stderr = "")
            }
            val output = parser.text()
            discard(session)
            return ShellResult(exitCode = null, stdout = output, stderr = SESSION_ENDED_MESSAGE)
        } catch (e: CancellationException) {
            session.active.set(null)
            discard(session)
            throw e
        }
    }

    private class Turn(val parser: PersistentOutputParser) {
        val done = CompletableDeferred<Unit>()

        fun onData(buffer: ByteArray, length: Int) {
            parser.feed(buffer, 0, length)
            if (parser.finished) done.complete(Unit)
        }

        fun onEof() {
            done.complete(Unit)
        }
    }

    private class Session(val chatId: String, val process: Process, var lastUsedAt: Long) {
        var initialDirectory: String? = null
        val mutex = Mutex()
        val writer: OutputStream = process.outputStream
        val active = AtomicReference<Turn?>(null)

        @Volatile
        var eof = false

        @Volatile
        var closed = false

        val alive: Boolean get() = !closed && !eof && process.isAlive

        private val reader = Thread({ readLoop() }, "aria-linux-session").apply {
            isDaemon = true
            start()
        }

        private fun readLoop() {
            val buffer = ByteArray(READ_BUFFER_BYTES)
            try {
                process.inputStream.use { input ->
                    while (true) {
                        val length = input.read(buffer)
                        if (length < 0) break
                        if (length > 0) active.get()?.onData(buffer, length)
                    }
                }
            } catch (e: IOException) {
                // The stream was closed while the session was being torn down.
            } finally {
                eof = true
                active.get()?.onEof()
            }
        }

        fun close() {
            closed = true
            runCatching { writer.close() }
            runCatching { process.destroyForcibly() }
            runCatching { process.inputStream.close() }
            runCatching { process.errorStream.close() }
        }
    }

    companion object {
        const val MAX_SESSIONS = 4
        const val IDLE_TIMEOUT_MS = 30 * 60_000L
        private const val SESSION_ENDED_MESSAGE =
            "The persistent Linux shell session ended (for example exit, exec or set -e) and its state was lost. " +
                "The next command starts a fresh session."
        private const val TIMED_OUT_MESSAGE =
            "The persistent Linux shell session was killed after the timeout and its state was reset. " +
                "Run setup commands (cd, export, ...) again; use background=true for long-running commands."
    }
}
