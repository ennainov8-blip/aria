package id.ai.aria.data.settings

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeSettingsTest {
    private fun switches(settings: ModeSettings) =
        listOf(settings.phoneControl, settings.shellAndFiles, settings.mcp, settings.multipleAgents)

    @Test
    fun `a user who never saw the onboarding keeps every feature on and lands in coding`() {
        val fresh = ModeSettings()
        assertFalse(fresh.onboarded)
        assertNull(fresh.defaultMode)
        assertEquals(ChatMode.CODING, fresh.effectiveDefaultMode)
    }

    @Test
    fun `the old developer preset migrates to coding`() {
        val developer = ModeSettings(onboarded = true, phoneControl = true, shellAndFiles = true, mcp = true, multipleAgents = true)
        assertEquals(ChatMode.CODING, developer.effectiveDefaultMode)
        assertEquals(listOf(true, true, true, true), switches(developer))
    }

    @Test
    fun `the old everyday preset migrates to daily`() {
        listOf(true, false).forEach { phone ->
            val everyday = ModeSettings(onboarded = true, phoneControl = phone, shellAndFiles = false, mcp = false, multipleAgents = false)
            assertEquals(ChatMode.DAILY, everyday.effectiveDefaultMode)
            assertEquals(listOf(phone, false, false, false), switches(everyday))
        }
    }

    @Test
    fun `the old both preset migrates to daily`() {
        val both = ModeSettings(onboarded = true, phoneControl = true, shellAndFiles = false, mcp = false, multipleAgents = true)
        assertEquals(ChatMode.DAILY, both.effectiveDefaultMode)
        assertEquals(listOf(true, false, false, true), switches(both))
    }

    @Test
    fun `a manual switch mix migrates to daily with the switches kept as they are`() {
        val mixes = listOf(
            ModeSettings(shellAndFiles = false) to listOf(true, false, true, true),
            ModeSettings(phoneControl = false) to listOf(false, true, true, true),
            ModeSettings(shellAndFiles = false, multipleAgents = false) to listOf(true, false, true, false),
            ModeSettings(mcp = false, multipleAgents = false) to listOf(true, true, false, false),
        )
        mixes.forEach { (mix, expected) ->
            assertEquals(ChatMode.DAILY, mix.effectiveDefaultMode)
            assertEquals(expected, switches(mix))
        }
    }

    @Test
    fun `an explicitly chosen default mode wins over the legacy derivation`() {
        val allOnButDaily = ModeSettings(defaultMode = ChatMode.DAILY)
        assertEquals(ChatMode.DAILY, allOnButDaily.effectiveDefaultMode)
        assertEquals(listOf(true, true, true, true), switches(allOnButDaily))

        val everydayButCoding = ModeSettings(defaultMode = ChatMode.CODING, shellAndFiles = false, mcp = false, multipleAgents = false)
        assertEquals(ChatMode.CODING, everydayButCoding.effectiveDefaultMode)
        assertEquals(listOf(true, false, false, false), switches(everydayButCoding))
    }

    @Test
    fun `choosing daily sets the default mode and turns the advanced switches off`() {
        val daily = ModeSettings().with(ChatMode.DAILY, phoneControl = false)
        assertEquals(ChatMode.DAILY, daily.defaultMode)
        assertEquals(ChatMode.DAILY, daily.effectiveDefaultMode)
        assertEquals(listOf(false, false, false, false), switches(daily))
        assertTrue(ModeSettings().with(ChatMode.DAILY, phoneControl = true).phoneControl)
    }

    @Test
    fun `choosing coding sets the default mode and turns everything on`() {
        val coding = ModeSettings(phoneControl = false, shellAndFiles = false, mcp = false, multipleAgents = false)
            .with(ChatMode.CODING, phoneControl = false)
        assertEquals(ChatMode.CODING, coding.defaultMode)
        assertEquals(ChatMode.CODING, coding.effectiveDefaultMode)
        assertEquals(listOf(true, true, true, true), switches(coding))
    }

    @Test
    fun `applying a mode does not touch the onboarding mark`() {
        assertTrue(ModeSettings(onboarded = true).with(ChatMode.DAILY, phoneControl = false).onboarded)
        assertTrue(ModeSettings(onboarded = true).with(ChatMode.CODING, phoneControl = false).onboarded)
    }

    @Test
    fun `settings stored before chat modes existed still decode`() {
        val json = Json { ignoreUnknownKeys = true }
        val stored = """{"onboarded":true,"phoneControl":true,"shellAndFiles":false,"mcp":false,"multipleAgents":true}"""
        val decoded = json.decodeFromString<ModeSettings>(stored)
        assertNull(decoded.defaultMode)
        assertEquals(ChatMode.DAILY, decoded.effectiveDefaultMode)
        assertEquals(listOf(true, false, false, true), switches(decoded))
    }
}
