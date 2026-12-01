package nodellm.gateway

import com.google.gson.JsonObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

fun main() {
    val locks=OwnerWorkspaceLocks();val busy=CountDownLatch(1);val release=CountDownLatch(1);val entered=CountDownLatch(1)
    val pool=Executors.newFixedThreadPool(4)
    try {
        val clientImport=pool.submit { locks.withOwner("client") { busy.countDown();check(release.await(5,TimeUnit.SECONDS)) } }
        check(busy.await(2,TimeUnit.SECONDS))
        val same=pool.submit { locks.withOwner("client") { entered.countDown() } }
        val master=pool.submit<Boolean> { locks.withOwner("master") { locks.withOwner("master") { true } } }
        check(master.get(2,TimeUnit.SECONDS));check(!entered.await(100,TimeUnit.MILLISECONDS))
        release.countDown();clientImport.get(2,TimeUnit.SECONDS);same.get(2,TimeUnit.SECONDS)
        // Exercise the real workspace under simultaneous owner writes and optimistic same-chat updates.
        val storage=UserWorkspace();val owners=(1..4).map { "owner-$it" }
        val jobs=owners.map { user -> pool.submit {
            repeat(20) { index -> storage.saveChat(user,null,JsonObject().apply {
                addProperty("title","$user $index");add("messages",com.google.gson.JsonArray().apply { add(JsonObject().apply { addProperty("type","user");addProperty("text",user) }) })
            }) }
        } };jobs.forEach { it.get(10,TimeUnit.SECONDS) }
        owners.forEach { user -> check(storage.list(user).size==20&&storage.list(user).all { it.get("title").asString.startsWith(user) }) }
        val chat=storage.createPaged("same-owner","Optimistic");val ready=CountDownLatch(2);val start=CountDownLatch(1)
        val outcomes=(1..2).map { index -> pool.submit<Boolean> {
            ready.countDown();check(start.await(3,TimeUnit.SECONDS))
            runCatching { storage.appendRows("same-owner",chat.get("id").asString,chat.get("version").asLong,listOf(JsonObject().apply { addProperty("type","user");addProperty("text","$index") })) }
                .fold({true},{check(it is ChatVersionConflict);false})
        } };check(ready.await(3,TimeUnit.SECONDS));start.countDown();check(outcomes.count { it.get(3,TimeUnit.SECONDS) }==1)
        check(storage.rows("same-owner",chat.get("id").asString,0).getAsJsonArray("messages").size()==1)
    } finally { release.countDown();pool.shutdownNow() }
    println("Workspace concurrency passed: busy client leaves master free, same owner serialized/reentrant, 80 parallel owner saves isolated, optimistic competing append has exactly one winner")
}
