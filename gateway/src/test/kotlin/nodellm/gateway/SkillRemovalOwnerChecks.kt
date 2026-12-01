package nodellm.gateway

import nodellm.core.*
import java.io.File
import java.nio.file.Files

/** Regression (S4 F3 follow-up): removing a model skill names its owner. Another owner's or the shared skill with the same name stays. */
fun main() {
    val root = Files.createTempDirectory("owner-removal").toFile()
    try {
        val alice = "3f2a0c1e-1111-4a2b-8c3d-000000000001"
        val bob = "3f2a0c1e-2222-4a2b-8c3d-000000000002"
        val packaged = setOf("code")
        fun entry(name: String, owner: String?) = ModelSkills.Entry(name, "Guide $name for tests.", "Body of $name.", 1, owner ?: "master", owner)
        val store = ModelSkills(root)
        // A private name cannot be taken while a shared skill has it, so the private copy is saved first.
        check(!store.save(entry("plan", alice), packaged))
        check(!store.save(entry("notes", bob), packaged))
        check(!store.save(entry("plan", null), packaged)) { "a shared skill may share a name with a client's private one" }
        check(store.list().count { it.name == "plan" } == 2)

        val before = File(root, "model-skills.json").readBytes()
        check(!store.remove("plan", bob) && File(root, "model-skills.json").readBytes().contentEquals(before)) {
            "removing for an owner with no such skill must change nothing" }
        check(!store.remove("code", null)) { "a packaged name is never in the registry" }
        check(store.remove("plan", alice)) { "the owner removes its own skill" }
        check(store.list().map { it.owner to it.name }.toSet() == setOf(null to "plan", bob to "notes")) {
            "alice's removal must leave the shared skill with the same name" }
        check(!store.remove("plan", alice)) { "a second removal finds nothing" }
        check(store.remove("plan", null) && store.list().map { it.name } == listOf("notes")) { "the shared skill is removed by its own owner token" }
        check(store.remove("notes", bob) && store.list().isEmpty())

        check(ModelSkills.ownerOf("shared") == null && ModelSkills.ownerOf(alice) == alice) { "owner tokens round-trip" }
        check(ModelSkills.ownerToken(null) == "shared" && ModelSkills.ownerToken(bob) == bob)
        check(listOf("", "a/b", "/").all { token -> runCatching { ModelSkills.ownerOf(token) }.isFailure }) { "malformed owner tokens are refused" }

        // Administration route: the owner is part of the path, and a request without an owner never removes anything.
        store.save(entry("plan", alice), packaged); store.save(entry("plan", null), packaged)
        val calls = mutableListOf<Pair<String?, String>>()
        val control = object : NodeControl {
            override fun snapshot(): Map<String, Any?> = emptyMap()
            override fun configureEngine(contextSize: Int, threads: Int) {}
            override fun setSystemPrompt(prompt: String) {}
            override fun setPort(port: Int) {}
            override fun setSearchKey(secret: String) {}
            override fun pickModel() {}
            override fun reloadModel() {}
            override fun forgetModelSkill(owner: String?, name: String): Boolean { calls += owner to name; return store.remove(name, owner) }
        }
        val routes = SkillAdminRoutes(SkillLibrary(File(root, "library")), control)
        fun delete(path: String) = routes.handle("DELETE", path, ByteArray(0))!!
        check(delete("/api/admin/skills/node/plan").status == 400 && calls.isEmpty()) { "an owner-less delete is refused" }
        check(delete("/api/admin/skills/node/shared/code").status == 404 && calls.last() == (null to "code")) { "packaged names are never removed" }
        check(delete("/api/admin/skills/node/$alice/plan").status == 200 && calls.last() == (alice to "plan"))
        check(store.list().map { it.owner to it.name } == listOf(null to "plan")) { "the route removed only alice's copy" }
        check(delete("/api/admin/skills/node/shared/plan").status == 200 && store.list().isEmpty()) { "shared removal targets the shared copy" }
        check(runCatching { delete("/api/admin/skills/node//plan") }.exceptionOrNull() is IllegalArgumentException) { "a blank owner is refused" }
        check(delete("/api/admin/skills/node/shared/a/plan").status == 400 && calls.size == 3) { "extra path segments are never removal targets" }
        println("Skill removal owner checks passed: removal names the owner, other owners and shared copies stay, route requires an owner")
    } finally { root.deleteRecursively() }
}
