package nodellm.gateway

import com.google.gson.Gson
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** Only measured usage aggregates: no prompts, outputs, client keys or per-request identifiers. */
data class ActivitySample(val model: String, val source: String, val input: Long?, val output: Long?,
                          val durationMs: Long, val firstTextMs: Long?)
data class ActivityBucket(val day: Long, val model: String, val source: String, val requests: Long = 0,
                          val input: Long = 0, val output: Long = 0, val unknown: Long = 0,
                          val durationMs: Long = 0, val firstTextMs: Long = 0, val firstTextSamples: Long = 0)
internal data class ActivityRecord(val startedAt: Long, val buckets: List<ActivityBucket>, val incomplete: Boolean = false)
class ActivityStore(private val root: File? = null, private val now: () -> Long = System::currentTimeMillis) {
    private val gson = Gson()
    private val memory = mutableMapOf<String, ActivityRecord>()
    private val failures = mutableSetOf<String>()
    companion object { const val DAYS = 365; const val MAX_BUCKETS = 4096 }
    private fun file(user: String): File? = root?.resolve(MessageDigest.getInstance("SHA-256").digest(user.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) } + ".json")
    private fun read(user: String): ActivityRecord {
        val file = file(user) ?: return memory[user] ?: ActivityRecord(now(), emptyList())
        if (!file.exists()) return ActivityRecord(now(), emptyList())
        check(file.length() <= 4L shl 20) { "Activity storage exceeds its limit" }
        return gson.fromJson(file.readText(), ActivityRecord::class.java).also { value ->
            check(value.startedAt >= 0 && value.buckets.size <= MAX_BUCKETS)
            value.buckets.forEach { check(it.day >= 0 && it.model.length <= 256 && it.source in setOf("chat","api") &&
                listOf(it.requests,it.input,it.output,it.unknown,it.durationMs,it.firstTextMs,it.firstTextSamples).all { n -> n >= 0 }) }
        }
    }
    @Synchronized fun purge(user: String) {
        file(user)?.let { file -> for (target in listOf(file, File(file.parentFile, file.name + ".partial"))) check(!target.exists() || target.delete()) }
        memory.remove(user); failures.remove(user)
    }
    private fun write(user: String, value: ActivityRecord) {
        val file = file(user) ?: run { memory[user] = value; return }
        check(file.parentFile.isDirectory || file.parentFile.mkdirs())
        val partial = File(file.parentFile,file.name + ".partial")
        val bytes = gson.toJson(value).toByteArray();check(bytes.size <= 4 shl 20)
        FileOutputStream(partial).use { it.write(bytes);it.fd.sync() }
        check(partial.renameTo(file)) { "Cannot commit activity storage" }
    }
    @Synchronized fun record(user: String, sample: ActivitySample) {
        try {
            require(sample.model.length in 1..256 && sample.source in setOf("chat","api"))
            require(listOfNotNull(sample.input,sample.output,sample.durationMs,sample.firstTextMs).all { it >= 0 })
            val value = read(user);val day = now()/86_400_000
            val rows = value.buckets.filter { it.day in (day-DAYS+1)..day }.toMutableList()
            val index = rows.indexOfFirst { it.day == day && it.model == sample.model && it.source == sample.source }
            val old = rows.getOrNull(index) ?: ActivityBucket(day,sample.model,sample.source)
            val next = old.copy(requests=old.requests+1,input=old.input+(sample.input ?: 0),output=old.output+(sample.output ?: 0),
                unknown=old.unknown+if(sample.input==null || sample.output==null) 1 else 0,durationMs=old.durationMs+sample.durationMs,
                firstTextMs=old.firstTextMs+(sample.firstTextMs ?: 0),firstTextSamples=old.firstTextSamples+if(sample.firstTextMs==null) 0 else 1)
            if(index < 0)rows.add(next) else rows[index]=next
            write(user,value.copy(buckets=rows.sortedBy { it.day }.takeLast(MAX_BUCKETS), incomplete=value.incomplete || user in failures));failures.remove(user)
        } catch(error: Exception) { failures.add(user);throw error }
    }
    @Synchronized fun view(user: String): Map<String,Any> {
        val value = read(user);val day = now()/86_400_000
        return mapOf("startedAt" to value.startedAt,"fromDay" to maxOf(day-DAYS+1, value.startedAt/86_400_000),
            "throughDay" to day,"retentionDays" to DAYS,"maximumBuckets" to MAX_BUCKETS,
            "incomplete" to (value.incomplete || user in failures),"buckets" to value.buckets.filter { it.day in (day-DAYS+1)..day })
    }
}
