package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*
import java.io.File
import java.nio.file.Files

private fun tempRoot(name: String): File = Files.createTempDirectory("nodellm-$name").toFile().also { it.deleteOnExit() }

/** F1 and F2 at the route level: unique userIds, 409 on a shared name, attach, and forget with an explicit purge. */
fun main() {
    val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    val keys = KeyRegistry()
    var savedLevels = emptyMap<String, PriorityLevel>()
    val queue = QueuePolicy(keys::priority, persist = { savedLevels = it })
    val tools = ToolPolicy()
    val control = FakeControl()
    val workspace = UserWorkspace(tempRoot("workspace"))
    val prompts = PromptStore(tempRoot("prompts"))
    val activityRoot = tempRoot("activity")
    val activity = ActivityStore(activityRoot, now = { 1_000L })
    val attachmentRoot = tempRoot("attachments")
    val attachments = AttachmentStore(attachmentRoot)
    val skillDirectory = tempRoot("skills")
    val skills = ModelSkills(skillDirectory)
    val eraser = UserDataEraser(workspace, attachments, knowledge = null, prompts = prompts, activity = activity,
        conversations = ConversationStore(tempRoot("conversations")), skills = skills)
    JobEngine(PriorityScheduler(queue), null).use { engine ->
        val gateway = Gateway(keys, engine, workspace = workspace, prompts = prompts, activity = activity,
            admin = AdminRoutes(keys, engine, queue, tools, control, eraser), limiter = RequestRateLimiter.unlimited())
        val withoutData = Gateway(keys, engine, admin = AdminRoutes(keys, engine, queue, tools, control), limiter = RequestRateLimiter.unlimited())
        fun native(method: String, path: String, body: String = "", on: Gateway = gateway) =
            on.nativeDispatch(master, method, path, "application/json", body.toByteArray())
        fun json(reply: Reply) = JsonParser.parseString(reply.body).asJsonObject
        fun clients() = json(native("GET", "/api/admin/clients")).getAsJsonArray("clients").map { it.asJsonObject }
        fun userOf(name: String) = clients().single { it["name"].asString == name }["userId"].asString

        val laptop = native("POST", "/api/admin/clients", """{"userId":"laptop","priority":"NORMAL","maximumTokens":256,"dailyTokenLimit":1000,"expiresAt":0}""")
        check(laptop.status == 201) { laptop.body }
        val laptopUser = userOf("laptop")
        check(laptopUser != "laptop" && laptopUser.length == 36) { "New key must get a random userId, got $laptopUser" }

        // F1: the same name is a 409 with a clear code; a wrong attach target is refused; nothing is created.
        val clash = native("POST", "/api/admin/clients", """{"userId":"Laptop","priority":"NORMAL","maximumTokens":256,"dailyTokenLimit":1000,"expiresAt":0}""")
        check(clash.status == 409 && json(clash).get("code").asString == "CLIENT_NAME_TAKEN") { clash.body }
        check(json(clash).get("existingUserId").asString == userOf("laptop")) { "The 409 names the existing user to attach to" }
        check(clients().size == 1)
        val wrong = native("POST", "/api/admin/clients", """{"userId":"laptop","attachToUser":"someone-else","priority":"NORMAL","maximumTokens":256,"dailyTokenLimit":1000,"expiresAt":0}""")
        check(wrong.status == 400 && json(wrong).get("code").asString == "ATTACH_TARGET_INVALID") { wrong.body }
        val second = native("POST", "/api/admin/clients", """{"userId":"laptop","attachToUser":"$laptopUser","priority":"NORMAL","maximumTokens":256,"dailyTokenLimit":1000,"expiresAt":0}""")
        check(second.status == 201) { second.body }
        check(clients().count { it["userId"].asString == laptopUser } == 2) { "The attached key shares the user" }
        // The registry lists keys in creation order: the first key is the laptop, the second its attached twin.
        val laptopId = clients().first()["id"].asString
        val secondId = clients().last()["id"].asString

        // F2: purge needs a revoked key (an active one is refused first), and is refused while another key still uses the user.
        workspace.saveChat(laptopUser, null, JsonParser.parseString("""{"title":"Trip","messages":[]}""").asJsonObject)
        prompts.save(laptopUser, null, "Brief", "Short answers.", null)
        activity.record(laptopUser, ActivitySample("model", "api", 1, 2, 10, null))
        attachments.create(laptopUser, "notes.txt", 3, null)
        // A skill is private to its owner only when `owner` names the user; a null owner is a shared skill.
        skills.save(ModelSkills.Entry("style-guide", "Writing style", "Use short sentences.", 1, laptopUser, owner = laptopUser), emptySet())
        skills.save(ModelSkills.Entry("house-rules", "Team rules", "Be kind.", 1, "master"), emptySet())
        workspace.saveChat("master", null, JsonParser.parseString("""{"title":"Mine","messages":[]}""").asJsonObject)
        val active = native("POST", "/api/admin/clients/$laptopId/forget", """{"purgeData":true}""")
        check(active.status == 409 && json(active).get("code").asString == "KEY_ACTIVE") { active.body }
        check(native("DELETE", "/api/admin/clients/$laptopId").status == 200)
        val refused = native("POST", "/api/admin/clients/$laptopId/forget", """{"purgeData":true}""")
        check(refused.status == 409 && json(refused).get("code").asString == "USER_DATA_IN_USE") { refused.body }
        check(clients().any { it["id"].asString == laptopId } && workspace.list(laptopUser).size == 1 && prompts.list(laptopUser).size == 1)

        // A purge flag that is not a boolean is refused; a plain forget keeps the data for the remaining key.
        check(native("POST", "/api/admin/clients/$secondId/forget", """{"purgeData":"yes"}""").status == 400)
        val plain = native("POST", "/api/admin/clients/$secondId/forget", """{"purgeData":false}""")
        check(plain.status == 200 && json(plain).get("dataDeleted").asBoolean.not()) { plain.body }
        check(workspace.list(laptopUser).size == 1) { "Forgetting one key without purge keeps the user's data" }

        // With no other key, the purge removes the user's data and never touches the master's.
        val purged = native("POST", "/api/admin/clients/$laptopId/forget", """{"purgeData":true}""")
        check(purged.status == 200 && json(purged).get("dataDeleted").asBoolean) { purged.body }
        check(workspace.list(laptopUser).isEmpty() && prompts.list(laptopUser).isEmpty())
        check(attachments.list(laptopUser).isEmpty() && activity.view(laptopUser) == ActivityStore(activityRoot, now = { 1_000L }).view(laptopUser))
        check(skills.list().none { it.requestedBy == laptopUser } && skills.list().any { it.name == "house-rules" }) { "Only the user's skills are removed" }
        check(workspace.list("master").size == 1) { "Master data is never touched" }
        check(clients().isEmpty() && native("POST", "/api/admin/clients/$laptopId/forget").status == 404)

        // Without a configured eraser the purge is refused before anything is deleted, and the key stays.
        check(native("POST", "/api/admin/clients", """{"userId":"solo","priority":"NORMAL","maximumTokens":256,"dailyTokenLimit":1000,"expiresAt":0}""", withoutData).status == 201)
        val soloId = clients().single()["id"].asString
        val unavailable = native("POST", "/api/admin/clients/$soloId/forget", """{"purgeData":true}""", withoutData)
        check(unavailable.status == 503 && json(unavailable).get("code").asString == "USER_DATA_UNAVAILABLE") { unavailable.body }
        check(clients().size == 1)
        // An empty body is the old forget request: it works and reports no data deleted.
        val legacyForget = native("POST", "/api/admin/clients/$soloId/forget", "", withoutData)
        check(legacyForget.status == 200 && !json(legacyForget).get("dataDeleted").asBoolean) { legacyForget.body }
        check(clients().isEmpty())
    }
    println("Client identity checks passed: random userIds, 409 on shared names, explicit attach, purge refused while shared, purge removes only the user's data")
}
