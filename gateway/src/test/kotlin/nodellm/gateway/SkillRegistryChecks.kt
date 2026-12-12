package nodellm.gateway

import nodellm.core.*
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/** Regression: one damaged skills registry (learned or master) made EVERY generation of every user answer 503, because the
 *  skill index enters each prompt, and blocked deleting skills. Now only that registry's skills drop out, bytes untouched. */
fun main() {
    val root = Files.createTempDirectory("skill-registry").toFile()
    fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    fun textSha(value: String) = sha(value.toByteArray())
    var checks = 0
    try {
        val learnedDir = File(root, "learned"); val masterDir = File(root, "master")
        val learned = ModelSkills(learnedDir); val master = SkillLibrary(masterDir)
        learned.save(ModelSkills.Entry("budget-notes", "Notes about a monthly budget.", "Step 1: list incomes.", 7, "user"), emptySet())
        val saved = master.save(null, "Tone", "master", "Answer briefly.", true)
        check(ModelSkills(learnedDir).list().single().name == "budget-notes" && SkillLibrary(masterDir).list().single() == saved); checks++
        val packaged = BuiltinSkills(learned) { name -> if (name == "skills/index.txt") "charts" else if (name == "skills/charts.md") "---\nname: charts\ndescription: Charts.\n---\nUse SVG." else null }
        val learnedFile = File(learnedDir, "model-skills.json"); val masterFile = File(masterDir, "skills.json")
        val healthyLearned = learnedFile.readBytes(); val healthyMaster = masterFile.readBytes()
        val damaged = listOf("[{".toByteArray(), "null".toByteArray(), "{}".toByteArray(), "[null]".toByteArray(), "[{}]".toByteArray(),
            byteArrayOf(0x5b, 0xff.toByte(), 0x5d), String(healthyLearned).replace("\"createdAt\":7", "\"createdAt\":\"7\"").toByteArray(),
            String(healthyLearned).replace("budget-notes", "Bad Name").toByteArray(), ("[" + String(healthyLearned).trim('[', ']') + "," + String(healthyLearned).trim('[', ']') + "]").toByteArray())
        for (bytes in damaged + listOf(ByteArray(ModelSkills.MAX_BYTES + 1) { 0x20 })) {
            learnedFile.writeBytes(bytes); val before = sha(bytes)
            check(runCatching { learned.list() }.exceptionOrNull() is SkillRegistryInvalid) { "learned rejected: ${String(bytes).take(40)}" }
            check(packaged.index(Identity("reader","native",Role.USER,Scopes.user)).contains("- charts:") && !packaged.index(Identity("reader","native",Role.USER,Scopes.user)).contains("budget-notes")) { "packaged skills stay listed" }
            check(sha(learnedFile.readBytes()) == before) { "a read never rewrites a damaged learned registry" }
            // A write tolerates the damage: valid records stay, invalid ones go, and the file is clean afterwards.
            check(runCatching { learned.remove("budget-notes", null) }.exceptionOrNull() !is SkillRegistryInvalid)
            check(runCatching { learned.list() }.isSuccess) { "remove rewrites the learned registry clean" }; checks += 5
        }
        learnedFile.writeBytes(healthyLearned)
        val overBudget = com.google.gson.Gson().toJson(listOf(
            saved.copy(name = "A", content = "x".repeat(800), sha256 = textSha("x".repeat(800))),
            saved.copy(id = java.util.UUID.randomUUID().toString(), name = "B", content = "y".repeat(800), sha256 = textSha("y".repeat(800)))
        )).toByteArray()
        val damagedMaster = damaged.take(6) + listOf(String(healthyMaster).replace("Answer briefly.", "Answer at length.").toByteArray(), overBudget, ByteArray(65_537) { 0x20 })
        for (bytes in damagedMaster) {
            masterFile.writeBytes(bytes); val before = sha(bytes)
            check(runCatching { master.list() }.exceptionOrNull() is SkillRegistryInvalid) { "master rejected: ${String(bytes).take(40)}" }
            check(master.context() == "")
            check(sha(masterFile.readBytes()) == before) { "a read never rewrites a damaged master registry" }
            check(runCatching { master.remove(saved.id) }.exceptionOrNull() !is SkillRegistryInvalid)
            check(runCatching { master.list() }.isSuccess) { "remove rewrites the master registry clean" }; checks += 5
        }
        // Byte budgets: max-size private bodies cannot starve the shared registry space of the master.
        val budgeted = ModelSkills(File(root, "budgeted"))
        fun big(ownerName: String, index: Int) = ModelSkills.Entry("$ownerName-$index", "d", "x".repeat(16_000), 1, ownerName, ownerName)
        for (ownerName in listOf("alice", "bobby", "carol")) for (index in 1..4) budgeted.save(big(ownerName, index), emptySet())
        check(runCatching { budgeted.save(big("alice", 5), emptySet()) }.exceptionOrNull() is IllegalArgumentException) { "per-owner byte budget refuses a fifth max-size skill" }
        check(runCatching { budgeted.save(big("davey", 1), emptySet()) }.exceptionOrNull() is IllegalArgumentException) { "private total byte budget refuses more max-size skills" }
        check(runCatching { budgeted.save(ModelSkills.Entry("master-guide", "d", "x".repeat(16_000), 1, "master"), emptySet()) }.isSuccess) { "shared space survives full private budgets" }
        check(runCatching { budgeted.save(ModelSkills.Entry("alice-1", "d", "small", 2, "alice", "alice"), emptySet()) }.isSuccess) { "replacing with a smaller body still works at the budget" }
        checks += 4
        // Every generation keeps working with both registries damaged.
        learnedFile.writeBytes("[{".toByteArray()); masterFile.writeBytes("null".toByteArray())
        val owner = Identity("master", "native", Role.MASTER, Scopes.user)
        val keys = KeyRegistry(); val key = keys.issue(owner, Channel.NATIVE, "client", Scopes.user); var prompt = ""
        val jobs = JobEngine(PriorityScheduler(QueuePolicy()), object : InferenceBackend {
            override val models = listOf(ModelCapabilities("fixture", true))
            override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters, cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
                prompt = parameters.skillContext; onText("ok"); return GenerationOutcome(FinishReason.STOP, 1, 1)
            }
            override fun close() = Unit
        }, keys::active)
        val gateway = Gateway(keys, jobs, workspace = UserWorkspace(), skillContext = { _, _ -> listOf(master.context(), packaged.index(Identity("reader","native",Role.USER,Scopes.user))).filter { it.isNotBlank() }.joinToString("\n\n") }, limiter = RequestRateLimiter.unlimited())
        try {
            val chat = gateway.dispatch("POST", "/v1/chat/completions", "Bearer ${key.secret}", "application/json", """{"model":"fixture","messages":[{"role":"user","content":"hi"}]}""".toByteArray())
            check(chat.status == 200 && "- charts:" in prompt) { "chat completions answer with packaged skills: ${chat.status} ${chat.body.take(120)}" }
            val job = gateway.dispatch("POST", "/api/jobs", "Bearer ${key.secret}", "application/json", """{"messages":[{"role":"user","content":"hi"}]}""".toByteArray())
            check(job.status == 202) { "jobs are admitted: ${job.status}" }; checks += 2
        } finally { jobs.close() }
    } finally { root.deleteRecursively() }
    println("Skill registry checks passed: $checks checks, damaged registries fail closed alone, generations keep packaged skills")
}
