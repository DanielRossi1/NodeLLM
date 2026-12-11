package nodellm.gateway

import nodellm.core.*
import java.io.File
import java.nio.file.Files

/** BUG-G2 skills: shared (24) and private (8 per user, 64 in all) budgets are separate; registries without requestedBy load;
 *  a damaged skill registry never blocks the purge. */
fun main() {
    val packaged = setOf("code")
    fun entry(name: String, owner: String?) = ModelSkills.Entry(name, "Guide $name for tests.", "Step one for $name.", 1, owner ?: "master", owner)
    fun refused(block: () -> Unit) = runCatching(block).isFailure
    val root = Files.createTempDirectory("skill-budget").toFile()
    val store = ModelSkills(root)
    // Private skills never use up the shared budget: 24 shared skills still fit once the clients have filled their share.
    for (user in 1..8) for (i in 1..8) check(!store.save(entry("u$user-skill-$i", "user$user"), packaged))
    check(refused { store.save(entry("extra-private", "user9"), packaged) }) { "private skills are capped at 64 in all" }
    for (i in 1..ModelSkills.SHARED_LIMIT) check(!store.save(entry("shared-$i", null), packaged)) { "shared slot $i still fits" }
    check(refused { store.save(entry("shared-25", null), packaged) }) { "the 24 shared slots are the master's own limit" }
    check(store.list().count { it.owner == null } == 24 && store.list().count { it.owner != null } == 64)
    check(ModelSkills(root).list().size == 88) { "a registry with the full budget still reads" }

    // A registry written before requestedBy was recorded loads: the owner (or the master for shared skills) stands in.
    val legacy = File(root, "legacy").apply { mkdirs() }
    File(legacy, "model-skills.json").writeText("""[{"name":"old-shared","description":"Old guide.","body":"Old.","createdAt":5},""" +
        """{"name":"old-private","description":"Old private.","body":"Old.","createdAt":6,"owner":"alice"}]""")
    val loaded = ModelSkills(legacy).list()
    check(loaded.first { it.name == "old-shared" }.let { it.owner == null && it.requestedBy == "master" })
    check(loaded.first { it.name == "old-private" }.let { it.owner == "alice" && it.requestedBy == "alice" })
    check(runCatching { ModelSkills(legacy).list() }.isSuccess) { "a missing requestedBy is accepted, not classified as damage" }

    // The purge removes the user's skills first, and a damaged registry is salvaged, so it cannot block the erase.
    val damaged = File(root, "damaged").apply { mkdirs() }
    File(damaged, "model-skills.json").writeText("[{not json")
    val workspace = UserWorkspace(Files.createTempDirectory("skill-budget-ws").toFile())
    workspace.saveChat("alice", null, com.google.gson.JsonParser.parseString("""{"title":"Keep","messages":[]}""").asJsonObject)
    val eraser = UserDataEraser(workspace, null, knowledge = null, prompts = PromptStore(Files.createTempDirectory("sb-prompts").toFile()),
        activity = ActivityStore(Files.createTempDirectory("sb-activity").toFile(), now = { 1L }), conversations = null, skills = ModelSkills(damaged))
    check(runCatching { eraser.erase("alice") }.isSuccess) { "a damaged registry no longer blocks the purge" }
    check(workspace.list("alice").isEmpty()) { "the user's data is erased despite the damaged registry" }
    check(ModelSkills(damaged).list().isEmpty()) { "the damaged registry was rewritten clean" }
    println("Skill budget checks passed: shared 24 and private 8 per user / 64 total are separate, legacy requestedBy loads, a damaged registry does not block the purge")
}
