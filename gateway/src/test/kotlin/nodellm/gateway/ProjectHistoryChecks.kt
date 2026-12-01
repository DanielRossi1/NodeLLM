package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonParser
import nodellm.core.*

/** Undo history of project files (B2): diff, retention cap, byte budget, version reads, restore and owner isolation. */
fun main() {
    val bob = Identity("bob", "b", Role.USER, Scopes.user)
    val workspace = UserWorkspace()
    fun call(user: String, method: String, target: String, body: String = ""): Reply = workspace.projectRoute(user, method, target, body.toByteArray())!!
    fun json(reply: Reply) = JsonParser.parseString(reply.body).asJsonObject
    fun save(base: String, path: String, content: String, expected: Long) =
        call("alice", "POST", "$base/write", """{"path":"$path","content":${Gson().toJson(content)},"expectedVersion":$expected}""")
    fun versions(base: String, path: String) = json(call("alice", "GET", "$base/history?path=$path")).getAsJsonArray("versions").map { it.asJsonObject }

    // Diff: changed lines only, with context; large changes are capped at 8 KiB.
    val small = ProjectDiff.unified("a.md", "one\ntwo\nthree\n", "one\n2\nthree\n")
    check("-two" in small && "+2" in small && " one" in small && ProjectDiff.unified("c.md", "same", "same").isEmpty()) { small }
    val large = ProjectDiff.unified("b.md", (1..3000).joinToString("\n") { "line $it" }, (1..3000).joinToString("\n") { "changed $it" })
    check(large.toByteArray().size <= ProjectDiff.MAX_BYTES && large.endsWith("diff truncated\n")) { large.length.toString() }

    val project = json(call("alice", "POST", "/api/projects", """{"title":"P"}""")).get("id").asString
    val base = "/api/projects/$project/files"

    // Retention: 25 saves keep the 20 newest replaced texts (versions 5 to 24); the current version 25 is not listed.
    for (version in 1..25) check(save(base, "docs/a.md", "text $version", version - 1L).status == 200)
    val kept = versions(base, "docs/a.md")
    check(kept.map { it.get("version").asLong } == (24L downTo 5L).toList()) { kept.toString() }
    check(kept.all { it.get("author").asString == "user" && it.get("sha256").asString.length == 64 && it.get("bytes").asLong > 0 })
    check(json(call("alice", "GET", "$base/version?path=docs/a.md&version=5")).get("content").asString == "text 5")
    check(runCatching { call("alice", "GET", "$base/version?path=docs/a.md&version=4") }.isFailure) { "evicted version still readable" }
    check(runCatching { call("alice", "GET", "$base/version?path=docs/a.md&version=x") }.isFailure)
    check(call("alice", "POST", "$base/history?path=docs/a.md").status == 405)

    // Restore is a new version by the user; the text it replaces joins the history.
    val restored = call("alice", "POST", "$base/restore", """{"path":"docs/a.md","version":5}""")
    check(restored.status == 200 && json(restored).get("version").asLong == 26L) { restored.body }
    check(json(call("alice", "POST", "$base/read", """{"path":"docs/a.md"}""")).get("content").asString == "text 5")
    check(versions(base, "docs/a.md").map { it.get("version").asLong } == (25L downTo 6L).toList())

    // Byte budget: ten saves of 30 KB replace nine texts; the oldest is evicted so the history stays within 256 KiB.
    val big = "x".repeat(30_000)
    for (version in 1..10) check(save(base, "big.md", "$version$big", version - 1L).status == 200)
    val bigKept = versions(base, "big.md")
    check(bigKept.map { it.get("version").asLong } == (9L downTo 2L).toList()) { bigKept.toString() }
    check(bigKept.sumOf { it.get("bytes").asLong } <= ProjectHistory.MAX_BYTES)

    // Owners: another user's project is not visible, and a failed restore leaves the file unchanged.
    check(runCatching { workspace.projectRoute("bob", "GET", "$base/history?path=docs/a.md", ByteArray(0)) }.isFailure) { "cross-owner history" }
    check(runCatching { call("alice", "POST", "$base/restore", """{"path":"docs/a.md","version":1}""") }.isFailure)
    check(json(call("alice", "POST", "$base/read", """{"path":"docs/a.md"}""")).get("version").asLong == 26L)
    println("Project history checks passed: diff with context and 8 KiB cap, 20-version retention, 256 KiB byte budget, version reads, restore as new version, owner isolation")
}
