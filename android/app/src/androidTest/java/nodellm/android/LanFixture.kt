package nodellm.android

import java.io.File
import com.google.gson.Gson
import nodellm.core.*

/** Expiring USER credential for real desktop LAN tests; never exports a master credential. */
object LanFixture {
    private fun file(node: NodeRuntime) = File(node.context.filesDir,"smoke/lan-fixture.json")
    /** [history] enables the temporary client's own history, needed only by history UI checks. */
    fun create(node: NodeRuntime, history: Boolean = false): Map<String,Any> {
        cleanup(node)
        val user = "lan-smoke-${java.util.UUID.randomUUID()}"
        val issued = node.keys.issue(node.master,Channel.NATIVE,user,Scopes.user,
            ClientSettings(expiresAt=System.currentTimeMillis()+600_000,maximumTokens=64,dailyTokenLimit=4096))
        val certificate = TlsIdentity(node).certificate.encoded
        val body = """{"displayName":"Client di prova","thinkingEffort":"low","historyEnabled":$history}""".toByteArray()
        check(node.gateway.dispatch("PATCH","/api/profile","Bearer ${issued.secret}","application/json",body).status == 200)
        val data = mapOf("id" to issued.id,"userId" to user,"secret" to issued.secret,"urls" to node.addresses().map { "https://$it:${node.serverPort}" },
            "certificateDer" to java.util.Base64.getEncoder().encodeToString(certificate))
        val file = file(node); check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs()); file.writeText(Gson().toJson(data))
        return mapOf("temporaryUserCreated" to true,"expiresInMinutes" to 10,"masterCredentialExported" to false)
    }
    fun cleanup(node: NodeRuntime): Map<String,Any> {
        val file = file(node)
        if (!file.exists()) return mapOf("fixtureAbsent" to true)
        val data = nodellm.gateway.JsonInput.objectFrom(file.readBytes()); val user = data.get("userId").asString
        require(user.startsWith("lan-smoke-")); java.util.UUID.fromString(user.removePrefix("lan-smoke-"))
        node.keys.revoke(node.master,Channel.NATIVE,data.get("id").asString)
        node.keys.forget(node.master,Channel.NATIVE,data.get("id").asString)
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(user.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
        val conversations=File(File(node.context.filesDir,"conversations"),hash)
        val records=conversations.listFiles()?.count { it.extension=="json" } ?: 0
        for(area in listOf("workspace","conversations","attachments")) {
            val directory=File(File(node.context.filesDir,area),hash)
            check(!directory.exists() || directory.deleteRecursively());check(!directory.exists())
        }
        for(suffix in listOf(".json",".json.partial")) {
            val usage=File(File(node.context.filesDir,"activity"),hash+suffix)
            check(!usage.exists() || usage.delete());check(!usage.exists())
        }
        check(file.delete())
        return mapOf("temporaryUserRevoked" to true,"temporaryDataRemoved" to true,"temporaryConversationRecordsRemoved" to records)
    }
}
