package id.ai.aria.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SecretFieldsTest {
    private val providers = """[{"id":"a","name":"One","apiKey":"sk-one","extraHeaders":[{"name":"X-Api-Key","value":"h1"},{"name":"Accept","value":"json"}]},{"id":"b","name":"Two","apiKey":"sk-two"}]"""

    @Test
    fun stripBlanksKeysAndSecretHeadersOnly() {
        val stripped = SecretFields.strip(providers)
        assertFalse("sk-one" in stripped)
        assertFalse("sk-two" in stripped)
        assertFalse("h1" in stripped)
        assertEquals(true, "json" in stripped && "One" in stripped)
    }

    @Test
    fun fillRestoresCurrentSecretsById() {
        val stripped = SecretFields.strip(providers)
        val current = providers.replace("sk-one", "sk-new").replace("h1", "h2")
        val filled = SecretFields.fill(stripped, current)
        assertEquals(true, "sk-new" in filled && "sk-two" in filled && "h2" in filled)
    }

    @Test
    fun plainValuesPassThrough() {
        assertEquals("6f1c-uuid", SecretFields.strip("6f1c-uuid"))
        assertEquals("true", SecretFields.fill("true", null))
    }
}
