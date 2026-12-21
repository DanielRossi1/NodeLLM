package nodellm.gateway

import nodellm.core.*
import java.io.File
import java.nio.file.Files

/** Regression (S4 F3): a client's skills.create saved a skill shared by every chat, able to overwrite the master's. Client
 *  skills are now private to their owner, never replace or shadow shared or packaged skills, and need the master's approval. */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val alice = Identity("alice", "key-a", Role.USER, Scopes.user)
    val bob = Identity("bob", "key-b", Role.USER, Scopes.user)
    val packaged = setOf("code")
    fun entry(name: String, owner: String?, body: String = "Step one for $name.") = ModelSkills.Entry(name, "Guide $name for tests.", body, 1, owner ?: "master", owner)
    fun refused(block: () -> Unit) = runCatching(block).isFailure
    val root = Files.createTempDirectory("owned-skills").toFile()
    try {
        val store = ModelSkills(root)
        check(!store.save(entry("shared-notes", null), packaged))
        check(!store.save(entry("alice-plan", "alice"), packaged))
        check(store.visible(alice).map { it.name }.toSet() == setOf("shared-notes", "alice-plan"))
        check(store.visible(bob).map { it.name } == listOf("shared-notes")) { "bob never sees alice's skill" }
        check(store.visible(master).map { it.name } == listOf("shared-notes")) { "the master context holds shared skills, not client skills" }
        check(refused { store.save(entry("shared-notes", "alice"), packaged) }) { "a client cannot overwrite a shared skill" }
        check(refused { store.save(entry("code", "alice"), packaged) }) { "a client cannot use a packaged name" }
        check(!store.save(entry("alice-plan", "bob"), packaged)) { "names are private per user: bob may reuse alice's name" }
        check(store.remove("alice-plan", "bob")) { "and removes only his own" }
        check(store.save(entry("alice-plan", "alice", "Updated."), packaged)) { "an owner replaces its own skill" }
        check(!store.save(entry("alice-plan", null), packaged) && store.visible(alice).single { it.name == "alice-plan" }.owner == null) {
            "a shared skill with the same name shadows nothing: alice's copy is hidden from her" }
        check(store.list().count { it.name == "alice-plan" } == 2)
        check(store.save(entry("shared-notes", null, "Version two."), packaged)) { "the master still replaces shared skills" }
        for (i in 1..8) check(!store.save(entry("bob-$i", "bob"), packaged))
        check(refused { store.save(entry("bob-9", "bob"), packaged) }) { "a user keeps at most 8 private skills" }
        check(store.save(entry("bob-8", "bob", "Changed."), packaged)) { "replacement is allowed at the private limit" }

        // Registries written before owners existed load as shared skills.
        val legacyDir = File(root, "legacy").apply { mkdirs() }
        File(legacyDir, "model-skills.json").writeText("""[{"name":"legacy-guide","description":"Old guide for tests.","body":"Old body.","createdAt":5,"requestedBy":"master"}]""")
        check(ModelSkills(legacyDir).list().single().owner == null && ModelSkills(legacyDir).visible(bob).single().name == "legacy-guide")
        File(legacyDir, "model-skills.json").writeText("""[{"name":"legacy-guide","description":"Old guide for tests.","body":"Old body.","createdAt":5,"requestedBy":"master","owner":7}]""")
        check(runCatching { ModelSkills(legacyDir).list() }.exceptionOrNull() is nodellm.core.SkillRegistryInvalid) { "a damaged owner fails closed" }
        File(legacyDir, "model-skills.json").writeText("""[{"name":"legacy-guide","description":"Old guide for tests.","body":"Old body.","createdAt":5,"requestedBy":"master","extra":1}]""")
        check(runCatching { ModelSkills(legacyDir).list() }.exceptionOrNull() is nodellm.core.SkillRegistryInvalid) { "unknown keys still fail closed" }

        // Prompt index and body lookup follow the identity; the admin view stays node-wide.
        store.save(entry("alice-only", "alice"), packaged)
        val library = BuiltinSkills(store) { null }
        check("- alice-only:" in library.index(alice) && "- alice-only:" !in library.index(bob) && "- shared-notes:" in library.index(bob))
        check(library.body(alice, "alice-only").contains("alice-only") && runCatching { library.body(bob, "alice-only") }.isFailure)
        check(library.body("alice-only").contains("alice-only")) { "administration still sees every skill" }

        // A client's skill can only be created after the master approves it, whatever the policy says.
        val allowAll = ToolPolicy(mapOf(ModelSkills.CREATE to Decision.ALLOW))
        val input = mapOf("name" to "alice-tip", "description" to "A tip for alice.", "content" to "Do X.")
        val clientRun = ToolRun(alice, ModelSkills.CREATE, input, 1000, "auto_allowed").also { ToolConsent.admit(it, allowAll, 1000) }
        check(clientRun.state == "WAITING_APPROVAL") { "client skill creation waits for the master" }
        val masterRun = ToolRun(master, ModelSkills.CREATE, input, 1000, "auto_allowed").also { ToolConsent.admit(it, allowAll, 1000) }
        check(masterRun.state == "QUEUED") { "the master's own skill keeps the policy's behaviour" }

        // Creation through the tool stores the owner and says where the skill is listed.
        val create = store.CreateTool({ packaged }) { 1L }
        check(create.execute(alice, input) { false }.output.contains("listed only for your chats") && store.visible(bob).none { it.name == "alice-tip" })
        check(create.execute(master, mapOf("name" to "team-tip", "description" to "A tip for everyone.", "content" to "Do Y.")) { false }
            .output.contains("listed for every chat") && store.visible(bob).any { it.name == "team-tip" })
    } finally { root.deleteRecursively() }
    println("Skill owner checks passed: private client skills, no overwrite or shadowing of shared or packaged skills, legacy registries read as shared, identity-scoped index and body, client creation approved by the master")
}
