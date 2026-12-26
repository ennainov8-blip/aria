package id.ai.aria.feature.onboarding

import id.ai.aria.data.settings.ChatMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingFlowTest {
    private fun facts(mode: ChatMode, provider: Boolean = false, assistant: Boolean = false, permissions: Boolean = false) =
        FlowFacts(mode, provider, assistant, permissions)

    @Test
    fun `the short path has only what a daily user needs`() {
        val steps = OnboardingFlow.full(facts(ChatMode.DAILY, provider = true))
        assertEquals(
            listOf(
                OnboardingStep.WELCOME, OnboardingStep.ABOUT, OnboardingStep.GOALS, OnboardingStep.EXPERIENCE, OnboardingStep.PLACES,
                OnboardingStep.MODE, OnboardingStep.PROVIDER, OnboardingStep.DONE,
            ),
            steps,
        )
    }

    @Test
    fun `agents abilities and the first agent appear for coding`() {
        val steps = OnboardingFlow.full(facts(ChatMode.CODING))
        assertTrue(OnboardingStep.AGENTS in steps && OnboardingStep.ABILITIES in steps && OnboardingStep.FIRST_AGENT in steps)
        assertTrue(steps.indexOf(OnboardingStep.FIRST_AGENT) < steps.indexOf(OnboardingStep.DONE))
    }

    @Test
    fun `provider assistant and permissions are shown only when needed`() {
        val bare = OnboardingFlow.full(facts(ChatMode.DAILY))
        assertFalse(OnboardingStep.PROVIDER in bare || OnboardingStep.ASSISTANT in bare || OnboardingStep.PERMISSIONS in bare)
        val needy = OnboardingFlow.full(facts(ChatMode.DAILY, provider = true, assistant = true, permissions = true))
        assertTrue(OnboardingStep.PROVIDER in needy && OnboardingStep.ASSISTANT in needy && OnboardingStep.PERMISSIONS in needy)
    }

    @Test
    fun `the order follows the plan`() {
        val steps = OnboardingFlow.full(facts(ChatMode.CODING, provider = true, assistant = true, permissions = true))
        assertEquals(steps, steps.sortedBy { it.ordinal })
        assertEquals(OnboardingStep.WELCOME, steps.first())
        assertEquals(OnboardingStep.DONE, steps.last())
    }

    @Test
    fun `retaking the quiz only asks the questions and shows the result`() {
        assertEquals(
            listOf(OnboardingStep.GOALS, OnboardingStep.EXPERIENCE, OnboardingStep.PLACES, OnboardingStep.MODE),
            OnboardingFlow.retake(),
        )
    }
}
