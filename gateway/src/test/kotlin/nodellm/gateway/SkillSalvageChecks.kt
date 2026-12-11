package nodellm.gateway

import nodellm.core.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files

/** Regressions (BUG-HUNTING 12-15): writes and purges survive a damaged skills registry (valid records kept, invalid dropped,
 *  no content logged); omitted packaged guides are readable; @mention preload cuts only at skill boundaries and says so;
 *  customize() refuses a multi-line description. */
fun main() {
    val root = Files.createTempDirectory("skill-salvage").toFile()
    val log = ByteArrayOutputStream(); val realErr = System.err; System.setErr(PrintStream(log, true))
    try { registries(root); packagedGuides(); mentions(); customize(root) } finally { System.setErr(realErr) }
    check("SECRET-BODY" !in log.toString()) { "logs must not carry record content" }
    println("Skill salvage checks passed: writes/purge tolerate damage, on-demand guides, mention boundaries, customize validation")
}

private fun registries(root: File) {
    val owned = File(root, "owned.json")
    val good = """{"owner":"alice","key":"a","value":"SECRET-BODY","updatedAt":1}"""
    owned.writeText("[$good,{"+"\"owner\":\"bob\",\"key\":\"b\",\"value\":\"v\",\"updatedAt\":2},{\"owner\":\"bob\",\"key\":\"bad\",\"value\":7,\"updatedAt\":2},{\"x\":1}]")
    val records = OwnedRecords(owned, "test records", OwnedRecords.Limits(10, 5, 100))
    check(runCatching { records.all() }.isFailure) { "reads stay strict" }
    records.put("carol", "c", "v", 3)
    check(records.all().map { it.owner }.sorted() == listOf("alice", "bob", "carol")) { "valid records survive a write" }
    owned.writeText("[{" + "\"owner\":\"alice\",\"key\":\"a\",\"value\":\"SECRET-BODY\"}, garbage")
    records.purge("alice"); check(records.all().isEmpty() && owned.readText().trim() == "[]") { "purge succeeds on a corrupt file" }
    owned.writeBytes(ByteArray(5 * 1024 * 1024) { 0x20 }); records.purge("alice"); check(records.all().isEmpty()) { "oversize file purged" }

    val dir = File(root, "learned"); val learned = ModelSkills(dir)
    fun entry(name: String) = ModelSkills.Entry(name, "Guide for $name.", "SECRET-BODY $name", 1, "master")
    learned.save(entry("keep-me"), emptySet())
    File(dir, "model-skills.json").let { it.writeText(it.readText().trimEnd(']') + ",{\"name\":\"Bad Name\"}]") }
    check(runCatching { learned.list() }.isFailure)
    check(!learned.save(entry("second"), emptySet())) { "save works despite an invalid record" }
    check(learned.list().map { it.name }.toSet() == setOf("keep-me", "second")) { "valid entries kept, invalid dropped" }
    File(dir, "model-skills.json").writeText("[{")
    check(!learned.remove("none", null) && learned.list().isEmpty()) { "remove cleans a fully unreadable file" }

    val libDir = File(root, "library"); val library = SkillLibrary(libDir)
    val saved = library.save(null, "Tone", "master", "Be brief.", true)
    File(libDir, "skills.json").let { it.writeText(it.readText().trimEnd(']') + ",{\"id\":1}]") }
    check(runCatching { library.list() }.isFailure)
    library.save(null, "Other", "master", "Be kind.", false)
    check(library.list().size == 2 && library.list().any { it.id == saved.id }) { "library save keeps valid records" }
}

private fun packagedGuides() {
    val files = (1..18).associate { "skills/g$it.md" to "---\nname: g$it\ndescription: Guide $it.\n---\nBody $it." } +
        ("skills/index.txt" to (1..18).joinToString("\n") { "g$it" })
    val builtin = BuiltinSkills { files[it] }
    val user = Identity("u", "native", Role.USER, Scopes.user)
    check("2 more skills" in builtin.index(user)) { "index announces the omitted guides" }
    check(builtin.body(user, "g18") == "Body 18." && builtin.body("g17") == "Body 17.") { "an omitted guide is loaded on demand" }
    check("g18" in builtin.reserved()) { "an omitted packaged name stays reserved" }
    check(runCatching { builtin.body(user, "g19") }.exceptionOrNull() is UnknownSkill)
}

private fun mentions() {
    val skill = "word ".repeat(10).trim()
    check(SkillMentions.fit(listOf("a" to skill)) == "Skill a (preloaded from @a):\n$skill")
    val big = (1..4000).joinToString("\n") { "line $it" }
    val text = SkillMentions.fit(listOf("one" to "x".repeat(5000), "two" to "y".repeat(5000), "three" to "z"))
    check("[Omitted: skill two" in text && "Skill three (preloaded from @three):\nz" in text && "x".repeat(5000) in text && "yyyy" !in text) { text.take(200) }
    val cut = SkillMentions.fit(listOf("long" to big))
    check("[Truncated: the rest of skill long" in cut && cut.substringBefore("\n[Truncated").lines().last().matches(Regex("line \\d+"))) { cut.takeLast(160) }
    check(cut.length <= 8_000) { "total budget respected" }
}

private fun customize(root: File) {
    val packaged = mapOf("skills/index.txt" to "charts", "skills/charts.md" to "---\nname: charts\ndescription: Charts.\n---\nUse SVG.")
    val learned = ModelSkills(File(root, "routes"))
    val overrides = SkillOverrides(OwnedRecords(File(root, "copies.json"), "skill copies", SkillOverrides.LIMITS))
    val builtin = BuiltinSkills(learned, overrides) { packaged[it] }
    val routes = SkillRoutes(builtin, learned, overrides, ChatSkillStore(OwnedRecords(null, "sel", ChatSkillStore.LIMITS)), { _, _ -> true }, { emptySet() })
    val alice = Identity("alice", "web", Role.USER, Scopes.user); val json = "application/json"
    fun put(description: String) = routes.handle(alice, "PUT", "/api/skills/custom/charts", json,
        """{"description":${com.google.gson.Gson().toJson(description)},"content":"Use canvas."}""".toByteArray())
    val bad = put("Line one\n---\nname: evil")
    check(bad?.status == 400 && "one line" in bad.body) { "${bad?.status} ${bad?.body}" }
    check(overrides.forOwner("alice").isEmpty()) { "nothing saved for a refused description" }
    check(put("Charts, my way.")?.status == 200 && overrides.forOwner("alice")["charts"]?.body == "Use canvas.")
}
