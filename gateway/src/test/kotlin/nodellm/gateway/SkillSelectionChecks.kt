package nodellm.gateway

import nodellm.core.*
import java.io.File
import java.nio.file.Files

/** Per-chat skill selection, deselected and invisible guides refused by skills.read, copies that override packaged guides for
 *  one user, reset, per-user isolation, @mention preloads and a damaged copy registry that keeps packaged guides usable. */
fun main() {
    val alice = Identity("alice", "key-a", Role.USER, Scopes.user)
    val bob = Identity("bob", "key-b", Role.USER, Scopes.user)
    val chat = "123e4567-e89b-12d3-a456-426614174000"
    val json = "application/json"
    val root = Files.createTempDirectory("skill-selection").toFile()
    try {
        val packaged = mapOf("skills/index.txt" to "charts\ncode",
            "skills/charts.md" to "---\nname: charts\ndescription: Draw charts. Use for graphs.\n---\nUse SVG.",
            "skills/code.md" to "---\nname: code\ndescription: Code guide.\n---\nRun tests first.")
        val learned = ModelSkills(File(root, "learned"))
        val overrides = SkillOverrides(OwnedRecords(File(root, "copies.json"), "skill copies", SkillOverrides.LIMITS))
        val chats = ChatSkillStore(OwnedRecords(File(root, "chats.json"), "chat selections", ChatSkillStore.LIMITS))
        val builtin = BuiltinSkills(learned, overrides) { packaged[it] }
        var clock = 1L
        // Alice has left "code" off by default; Bob has every allowed guide on.
        val routes = SkillRoutes(builtin, learned, overrides, chats, { _, _ -> true },
            { id -> if (id.userId == "alice") setOf("code") else emptySet() }, { clock++ })
        check(routes.selection(alice, null, true) == setOf("charts")) { "defaults minus the profile's left-off guides" }
        check(routes.selection(bob, null, true) == setOf("charts", "code")) { "every allowed guide by default" }
        check(routes.selection(bob, null, false) == null) { "no restriction when skills.read is not offered (index unchanged)" }
        check(routes.selection(alice, listOf("code", "unknown-name"), true) == setOf("code")) { "a request keeps only allowed names" }

        // Per-chat round trip through the HTTP contract.
        check(routes.handle(alice, "PUT", "/api/chats/$chat/skills", json, """{"skills":["charts"]}""".toByteArray())?.status == 200)
        check(routes.handle(alice, "GET", "/api/chats/$chat/skills", null, ByteArray(0))?.body?.contains("\"charts\"") == true) { "selection restored" }
        check(routes.handle(alice, "PUT", "/api/chats/$chat/skills", json, """{"skills":["no-such"]}""".toByteArray())?.status == 400) { "unknown name refused" }
        check(routes.handle(alice, "PUT", "/api/chats/$chat/skills", json, """{"skills":"charts"}""".toByteArray())?.status == 400) { "list required" }
        check(routes.handle(alice, "GET", "/api/chats/$chat/skills", null, ByteArray(0))?.body?.contains("\"charts\"") == true) { "bad put changes nothing" }
        check(routes.handle(alice, "PUT", "/api/chats/$chat/skills", null, """{"skills":["charts"]}""".toByteArray())?.status == 415) { "JSON type required" }

        // Another user's chat is never selectable: the owner check comes before any write.
        val owned = SkillRoutes(builtin, learned, overrides, chats, { id, _ -> id.userId == "alice" }, { emptySet() }, { clock++ })
        check(owned.handle(bob, "PUT", "/api/chats/$chat/skills", json, """{"skills":["code"]}""".toByteArray())?.status == 404) { "foreign chat refused" }
        check(chats.get("bob", chat) == null) { "nothing written for a foreign chat" }

        // skills.read refuses a deselected guide and an invisible one with a clear, client-safe reason.
        val onlyCharts = routes.selection(alice, listOf("charts"), true)
        check(runCatching { builtin.body(alice, "code", onlyCharts) }.exceptionOrNull() is SkillNotSelected) { "deselected guide refused" }
        check(runCatching { builtin.body(alice, "missing", onlyCharts) }.exceptionOrNull() is UnknownSkill) { "invisible guide refused" }
        check(builtin.body(alice, "charts", onlyCharts) == "Use SVG.") { "selected guide read" }
        check(builtin.index(alice, onlyCharts).contains("- charts:") && !builtin.index(alice, onlyCharts).contains("- code:")) { "index lists only selected" }

        // Copies: override for alice only, reset restores the packaged text, the original file never changes.
        check(routes.handle(alice, "PUT", "/api/skills/custom/charts", json, """{"description":"My charts.","content":"Use PNG."}""".toByteArray())?.status == 200)
        check(builtin.body(alice, "charts") == "Use PNG." && builtin.body(bob, "charts") == "Use SVG.") { "copy overrides for its owner only" }
        check(builtin.skills.single { it.name == "charts" }.body == "Use SVG.") { "packaged original unchanged" }
        check(routes.handle(alice, "PUT", "/api/skills/custom/no-such", json, """{"description":"x","content":"y"}""".toByteArray())?.status == 400) { "only packaged guides are customized" }
        check(routes.handle(alice, "DELETE", "/api/skills/custom/charts", null, ByteArray(0))?.status == 200)
        check(builtin.body(alice, "charts") == "Use SVG.") { "reset returns the packaged text" }
        check(routes.handle(alice, "DELETE", "/api/skills/custom/charts", null, ByteArray(0))?.status == 404) { "nothing left to reset" }

        // Own guides: private to the owner, never shadowing a packaged name.
        check(routes.handle(alice, "PUT", "/api/skills/own/budget-notes", json, """{"description":"Budget plan.","content":"Step 1: list income."}""".toByteArray())?.status == 200)
        check(builtin.visible(alice).any { it.name == "budget-notes" } && builtin.visible(bob).none { it.name == "budget-notes" }) { "own guide isolated" }
        check(routes.handle(alice, "PUT", "/api/skills/own/charts", json, """{"description":"Mine.","content":"x"}""".toByteArray())?.status == 400) { "own guide cannot take a packaged name" }
        check(routes.handle(alice, "GET", "/api/skills/budget-notes", null, ByteArray(0))?.body?.contains("Step 1: list income.") == true) { "full text readable" }
        check(routes.handle(bob, "GET", "/api/skills/budget-notes", null, ByteArray(0))?.status == 404) { "foreign guide not found" }
        check(routes.handle(alice, "DELETE", "/api/skills/own/budget-notes", null, ByteArray(0))?.status == 200)

        // @mention preload: only a selected, visible guide enters the turn notes.
        val request = GenerationRequest(listOf(ChatMessage("user", "Please use @code and @charts for this.")), null, GenerationParameters())
        val preloaded = SkillMentions.apply(builtin, alice, request, setOf("charts")).parameters.turnNotes
        check("Use SVG." in preloaded && "Run tests first." !in preloaded) { "only the selected mention preloads" }
        check(SkillMentions.apply(builtin, alice, request, setOf("code")).parameters.turnNotes.contains("Run tests first.")) { "selected mention preloads" }
        check(SkillMentions.names("mail a@code and @charts-2, @Bad") == listOf("charts-2")) { "email-like text and invalid names ignored" }
        check(SkillMentions.apply(builtin, alice, request, emptySet()).parameters.turnNotes.isBlank()) { "empty selection preloads nothing (skills.read not offered path)" }
        check(routes.saved(alice, chat) == listOf("charts")) { "saved selection readable for runs that omit the field" }

        // Deleted chats free their selection slot: the per-owner cap must not brick later chats.
        val small = ChatSkillStore(OwnedRecords(null, "sel", OwnedRecords.Limits(total = 10, perOwner = 2, valueBytes = 4096)))
        val chatA = "123e4567-e89b-12d3-a456-426614174001"; val chatB = "123e4567-e89b-12d3-a456-426614174002"; val chatC = "123e4567-e89b-12d3-a456-426614174003"
        small.put("alice", chatA, listOf("charts"), 1L); small.put("alice", chatB, listOf("charts"), 2L)
        check(runCatching { small.put("alice", chatC, listOf("charts"), 3L) }.isFailure) { "per-owner cap reached" }
        small.removeMissing("alice") { it == chatB }
        check(small.get("alice", chatA) == null && small.get("alice", chatB) == listOf("charts")) { "missing chats pruned" }
        small.put("alice", chatC, listOf("charts"), 4L)
        check(small.get("alice", chatC) == listOf("charts")) { "slot freed for a new chat" }

        // Erasing a client removes its copies and chat selections; another user's records stay.
        check(routes.handle(alice, "PUT", "/api/skills/custom/code", json, """{"description":"Code copy.","content":"Copy text."}""".toByteArray())?.status == 200)
        overrides.purge("alice"); chats.purge("alice")
        check(builtin.body(alice, "code") == "Run tests first." && chats.get("alice", chat) == null) { "erased client loses copies and selections" }
        check(chats.get("bob", chat) == null && routes.handle(bob, "GET", "/api/skills", null, ByteArray(0))?.status == 200) { "other users keep working" }

        // A damaged copy registry keeps every packaged guide usable.
        File(root, "copies.json").writeText("[{")
        check(runCatching { builtin.index(alice) }.isSuccess && builtin.index(alice).contains("- charts:")) { "damaged copies fall back to packaged" }
        println("Skill selection checks passed: per-chat selection, refusal, copies, reset, isolation, mentions")
    } finally { root.deleteRecursively() }
}
