package nodellm.android
import android.content.Context
import android.util.AtomicFile
import com.google.gson.Gson
import nodellm.core.*
import java.io.File
import java.util.UUID

private val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
private val gson = Gson()
private fun settings(): ClientSettings {
    val days = (0 until UsageHistory.DAYS).map { DayUsage(Long.MAX_VALUE-it, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE) }
    return ClientSettings(createdAt=Long.MAX_VALUE, expiresAt=Long.MAX_VALUE, dailyTokenLimit=100_000_000,
        usageDay=Long.MAX_VALUE, usedTokens=Long.MAX_VALUE, promptTokens=Long.MAX_VALUE, completionTokens=Long.MAX_VALUE,
        requestCount=Long.MAX_VALUE, revokedAt=Long.MAX_VALUE, lastUsedAt=Long.MAX_VALUE, daily=days)
}
private fun records() = (1..256).map {
    KeyRecord(Identity("<".repeat(64),UUID.randomUUID().toString(),Role.USER,Scopes.user),"f".repeat(64),settings())
}
fun main(args: Array<String>) {
    val root=File(args[0]);check(!root.exists());check(root.mkdirs())
    var checks=0
    fun verified(condition: Boolean) { check(condition);checks++ }
    fun directory(name: String) = File(root,name).also { check(it.mkdir()) }
    val crossing=directory("crossing");val file=File(crossing,"user-keys.json")
    val registry=KeyStorage(Context(crossing)).registry();var count=0
    while (!file.exists() || file.length()<=256_000) {
        // Display names are unique per user: a counter keeps every name distinct while the record size grows.
        registry.issue(master,Channel.NATIVE,"<".repeat(56)+"%08d".format(count),Scopes.user,settings());count++
        check(count<=256)
    }
    val saved=file.readBytes()
    val reload=runCatching { KeyStorage(Context(crossing)).registry().list(master,Channel.NATIVE).size }
    verified(reload.getOrThrow()==count)
    verified(file.readBytes().contentEquals(saved))
    val maximum=directory("maximum");val largest=gson.toJson(records()).toByteArray(Charsets.UTF_8)
    verified(largest.size>256_000 && largest.size<2*1024*1024)
    val maxFile=File(maximum,"user-keys.json");maxFile.writeBytes(largest)
    val full=runCatching { KeyStorage(Context(maximum)).registry() }
    verified(full.getOrThrow().list(master,Channel.NATIVE).size==256)
    run {
        verified(runCatching { full.getOrThrow().issue(master,Channel.NATIVE,"extra",Scopes.user) }.isFailure)
        verified(maxFile.readBytes().contentEquals(largest))
        val boundary=directory("boundary");val boundFile=File(boundary,"user-keys.json")
        val padded=ByteArray(2*1024*1024) { 32 };padded[0]=91;padded[1]=93;boundFile.writeBytes(padded)
        verified(KeyStorage(Context(boundary)).registry().list(master,Channel.NATIVE).isEmpty())
        boundFile.appendBytes(byteArrayOf(32))
        verified(runCatching { KeyStorage(Context(boundary)).registry() }.isFailure)
        verified(boundFile.length()==2*1024*1024+1L)
        val safe=directory("write-guard");val safeFile=File(safe,"user-keys.json")
        val keys=KeyStorage(Context(safe)).registry();val issued=keys.issue(master,Channel.NATIVE,"small",Scopes.user)
        val before=safeFile.readBytes();val starts=AtomicFile.starts
        verified(runCatching { keys.issue(master,Channel.NATIVE,"<".repeat(360_000),Scopes.user) }.isFailure)
        verified(AtomicFile.starts==starts && safeFile.readBytes().contentEquals(before))
        verified(keys.list(master,Channel.NATIVE).size==1 && keys.authenticate(issued.secret)!=null)
        for(fault in listOf("start","finish")) {
            AtomicFile.failStart=fault=="start";AtomicFile.failFinish=fault=="finish"
            verified(runCatching { keys.revoke(master,Channel.NATIVE,issued.id) }.isFailure)
            verified(safeFile.readBytes().contentEquals(before) && keys.authenticate(issued.secret)!=null)
            AtomicFile.failStart=false;AtomicFile.failFinish=false
        }
        verified(keys.revoke(master,Channel.NATIVE,issued.id) && keys.authenticate(issued.secret)==null)
        verified(KeyStorage(Context(safe)).registry().details(master,Channel.NATIVE).single().second.revokedAt>0)
    }
    for((name,raw) in listOf("corrupt" to "{", "master-record" to gson.toJson(listOf(KeyRecord(master,"f".repeat(64)))))) {
        val d=directory(name);val f=File(d,"user-keys.json");f.writeText(raw)
        verified(runCatching { KeyStorage(Context(d)).registry() }.isFailure)
        verified(f.readText()==raw)
    }
    val legacy=directory("legacy");val old=KeyRecord(Identity("legacy",UUID.randomUUID().toString(),Role.USER,Scopes.user),"a".repeat(64))
    File(legacy,"user-keys.json").writeText(gson.toJson(listOf(old)))
    verified(KeyStorage(Context(legacy)).registry().details(master,Channel.NATIVE).single().second.maximumTokens==2048)
    println(gson.toJson(mapOf("checks" to checks,"crossedOldReadLimitAtRecords" to count,
        "crossingBytes" to saved.size,"maximumSyntheticRouteBoundRecordsBytes" to largest.size,"phoneActions" to 0,
        "scope" to "Actual KeyStorage JVM source with Context/AtomicFile stand-ins; no Android durability claim")))
}
