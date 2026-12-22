package id.ai.aria.system.python

import org.junit.Test

class AriaRunnerTest {
    @Test
    fun `the runner stops a script on request and keeps outputs apart`() = HostPythonSuite.run("test_aria_runner.py")
}
