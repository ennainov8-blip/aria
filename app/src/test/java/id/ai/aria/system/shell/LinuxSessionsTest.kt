package id.ai.aria.system.shell

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinuxSessionsTest {
    private fun sessions(
        max: Int = 4,
        idle: Long = 30 * 60_000L,
        clock: () -> Long = { 0L },
    ) = LinuxSessions(
        startProcess = { ProcessBuilder("/bin/sh").redirectErrorStream(true).start() },
        maxSessions = max,
        idleTimeoutMs = idle,
        clock = clock,
    )

    @Test
    fun `cd and export persist between calls`() = runBlocking {
        val sessions = sessions()
        try {
            val first = sessions.run("chat", "cd /tmp && export FOO=bar", 5_000)
            assertEquals(0, first.exitCode)
            val second = sessions.run("chat", "pwd; echo \$FOO", 5_000)
            assertEquals(0, second.exitCode)
            assertEquals("/tmp\nbar\n", second.stdout)
        } finally {
            sessions.closeAll()
        }
    }

    @Test
    fun `shell functions persist between calls`() = runBlocking {
        val sessions = sessions()
        try {
            sessions.run("chat", "greet() { echo hi \"\$1\"; }", 5_000)
            val result = sessions.run("chat", "greet world", 5_000)
            assertEquals(0, result.exitCode)
            assertEquals("hi world\n", result.stdout)
        } finally {
            sessions.closeAll()
        }
    }

    @Test
    fun `heredocs and stdin readers finish without hanging`() = runBlocking {
        val sessions = sessions()
        try {
            val heredoc = sessions.run("chat", "cat <<EOF\nhello heredoc\nEOF", 5_000)
            assertEquals(0, heredoc.exitCode)
            assertEquals("hello heredoc\n", heredoc.stdout)

            val cat = sessions.run("chat", "cat; echo after-cat", 5_000)
            assertEquals(0, cat.exitCode)
            assertFalse(cat.timedOut)
            assertEquals("after-cat\n", cat.stdout)

            val read = sessions.run("chat", "read line; echo rc=\$?", 5_000)
            assertEquals(0, read.exitCode)
            assertEquals("rc=1\n", read.stdout)
        } finally {
            sessions.closeAll()
        }
    }

    @Test
    fun `an unclosed quote reports a syntax error and keeps the session`() = runBlocking {
        val sessions = sessions()
        try {
            val broken = sessions.run("chat", "echo \"unclosed", 5_000)
            assertFalse(broken.timedOut)
            assertNotNull(broken.exitCode)
            assertTrue(broken.exitCode != 0)
            assertTrue(broken.stdout.contains("syntax error"))
            val next = sessions.run("chat", "echo alive", 5_000)
            assertEquals(0, next.exitCode)
            assertEquals("alive\n", next.stdout)
        } finally {
            sessions.closeAll()
        }
    }

    @Test
    fun `exit ends the session and the next call starts fresh`() = runBlocking {
        val sessions = sessions()
        try {
            sessions.run("chat", "export KEEP=1", 5_000)
            val exited = sessions.run("chat", "exit 3", 5_000)
            assertNull(exited.exitCode)
            assertFalse(exited.timedOut)
            assertTrue(exited.stderr.contains("session"))
            val fresh = sessions.run("chat", "echo keep=\${KEEP:-none}", 5_000)
            assertEquals(0, fresh.exitCode)
            assertEquals("keep=none\n", fresh.stdout)
        } finally {
            sessions.closeAll()
        }
    }

    @Test
    fun `set -e failing command ends the session instead of reporting success`() = runBlocking {
        val sessions = sessions()
        try {
            val set = sessions.run("chat", "set -e", 5_000)
            assertEquals(0, set.exitCode)
            val failed = sessions.run("chat", "false", 5_000)
            assertNull(failed.exitCode)
            val fresh = sessions.run("chat", "echo ok", 5_000)
            assertEquals(0, fresh.exitCode)
            assertEquals("ok\n", fresh.stdout)
        } finally {
            sessions.closeAll()
        }
    }

    @Test
    fun `a timeout kills the session and resets its state`() = runBlocking {
        val sessions = sessions()
        try {
            sessions.run("chat", "export X=1", 5_000)
            val started = System.currentTimeMillis()
            val timedOut = sessions.run("chat", "sleep 5", 300)
            val elapsed = System.currentTimeMillis() - started
            assertTrue(timedOut.timedOut)
            assertNull(timedOut.exitCode)
            assertTrue(timedOut.stderr.contains("reset"))
            assertTrue("took $elapsed ms", elapsed < 3_000)
            val fresh = sessions.run("chat", "echo x=\${X:-none}", 5_000)
            assertEquals(0, fresh.exitCode)
            assertEquals("x=none\n", fresh.stdout)
        } finally {
            sessions.closeAll()
        }
    }

    @Test
    fun `large output is capped with a cut notice`() = runBlocking {
        val sessions = sessions()
        try {
            val result = sessions.run("chat", "head -c 400000 /dev/zero | tr '\\0' x", 10_000)
            assertEquals(0, result.exitCode)
            assertTrue(result.stdout.contains("bytes cut"))
            assertTrue(result.stdout.length <= 256 * 1024 + 64)
        } finally {
            sessions.closeAll()
        }
    }

    @Test
    fun `different chats keep separate sessions`() = runBlocking {
        val sessions = sessions()
        try {
            sessions.run("a", "export ONLY_A=1", 5_000)
            val b = sessions.run("b", "echo \${ONLY_A:-none}", 5_000)
            assertEquals("none\n", b.stdout)
            val a = sessions.run("a", "echo \$ONLY_A", 5_000)
            assertEquals("1\n", a.stdout)
        } finally {
            sessions.closeAll()
        }
    }

    @Test
    fun `the least recently used session is evicted at the limit`() = runBlocking {
        var now = 0L
        val sessions = sessions(max = 2, clock = { now })
        try {
            now = 100
            sessions.run("a", "export A=1", 5_000)
            now = 200
            sessions.run("b", "export B=1", 5_000)
            now = 300
            sessions.run("a", "echo touch", 5_000) // a is now most recent, b is the least recently used
            now = 400
            sessions.run("c", "echo c", 5_000) // evicts b
            val a = sessions.run("a", "echo a=\${A:-none}", 5_000) // still alive, state kept
            assertEquals("a=1\n", a.stdout)
            val b = sessions.run("b", "echo b=\${B:-none}", 5_000) // was evicted: starts fresh
            assertEquals("b=none\n", b.stdout)
        } finally {
            sessions.closeAll()
        }
    }

    @Test
    fun `an idle session is killed and recreated`() = runBlocking {
        var now = 0L
        val sessions = sessions(idle = 1_000, clock = { now })
        try {
            sessions.run("a", "export A=1", 5_000)
            now += 2_000
            val fresh = sessions.run("a", "echo a=\${A:-none}", 5_000)
            assertEquals("a=none\n", fresh.stdout)
            assertEquals(0, fresh.exitCode)
        } finally {
            sessions.closeAll()
        }
    }

    @Test
    fun `calls on the same chat are serialized while other chats run in parallel`() = runBlocking {
        val sessions = sessions()
        try {
            sessions.run("a", "export A=1", 5_000)
            sessions.run("b", "export B=1", 5_000)
            coroutineScope {
                val slow = async { sessions.run("a", "echo one; sleep 0.3; echo two", 5_000) }
                val fast = async { sessions.run("b", "echo three", 5_000) }
                val other = async { sessions.run("a", "echo four", 5_000) }
                assertEquals("one\ntwo\n", slow.await().stdout)
                assertEquals("three\n", fast.await().stdout)
                assertEquals("four\n", other.await().stdout)
            }
        } finally {
            sessions.closeAll()
        }
    }

    @Test
    fun `the initial directory is where the session starts and a change moves it`() = runBlocking {
        val sessions = sessions()
        try {
            val first = sessions.run("chat", "pwd", 5_000, initialDirectory = "/tmp")
            assertEquals(0, first.exitCode)
            assertEquals("/tmp\n", first.stdout)

            // The model moving elsewhere is not undone by the same initial directory.
            sessions.run("chat", "cd /", 5_000, initialDirectory = "/tmp")
            assertEquals("/\n", sessions.run("chat", "pwd", 5_000, initialDirectory = "/tmp").stdout)

            // A different project folder moves the session again.
            assertEquals("/usr\n", sessions.run("chat", "pwd", 5_000, initialDirectory = "/usr").stdout)
        } finally {
            sessions.closeAll()
        }
    }

    @Test
    fun `a missing initial directory warns and the command still runs`() = runBlocking {
        val sessions = sessions()
        try {
            val result = sessions.run("chat", "echo still-ran", 5_000, initialDirectory = "/no/such/folder")
            assertEquals(0, result.exitCode)
            assertTrue(result.stdout, result.stdout.contains("still-ran"))
            assertTrue(result.stdout, result.stdout.contains("/no/such/folder"))
        } finally {
            sessions.closeAll()
        }
    }

    @Test
    fun `a missing initial directory is retried once it exists`() = runBlocking {
        val sessions = sessions()
        val folder = java.io.File("/tmp/aria-project-retry-${System.nanoTime()}")
        try {
            val missing = sessions.run("chat", "echo first", 5_000, initialDirectory = folder.path)
            assertTrue(missing.stdout, missing.stdout.contains("first"))

            folder.mkdirs()
            val moved = sessions.run("chat", "pwd", 5_000, initialDirectory = folder.path)
            assertEquals(folder.path + "\n", moved.stdout)
        } finally {
            sessions.closeAll()
            folder.delete()
        }
    }

    @Test
    fun `a new session starts after the registry closed every session`() = runBlocking {
        val sessions = sessions()
        sessions.run("chat", "export GONE=1", 5_000)
        sessions.closeAll()
        val fresh = sessions.run("chat", "echo gone=\${GONE:-none}", 5_000)
        assertEquals(0, fresh.exitCode)
        assertEquals("gone=none\n", fresh.stdout)
        sessions.closeAll()
    }
}
