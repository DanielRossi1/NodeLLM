package nodellm.android

import android.content.Context

/** MCP server tokens in the Android Keystore, one slot per server; a blank value removes the slot. */
class McpSecretCodec(private val context: Context) : nodellm.gateway.SecretVault {
    private fun secret(slot: String) = EncryptedSecret(context, slot, "nodellm-mcp-secret")
    override fun read(slot: String): String? = secret(slot).read()
    override fun save(slot: String, secret: String) = secret(slot).save(secret)
}
