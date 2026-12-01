package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.util.UUID

fun main() {
    val source=UserWorkspace();val user="history-fault-owner"
    val project=source.projectRoute(user,"POST","/api/projects","""{"title":"Work"}""".toByteArray())!!
    val projectId=JsonInput.objectFrom(project.body.toByteArray()).get("id").asString
    source.projectRoute(user,"POST","/api/projects/$projectId/files/write","""{"path":"main.js","content":"return 7;","expectedVersion":0}""".toByteArray())
    var chat=source.createPaged(user,"Fault fixture",projectId=projectId)
    val rows=(1..3).map { JsonObject().apply { addProperty("type",if(it%2==1)"user" else "assistant");addProperty("text","Row $it 🚀") } }
    chat=source.appendRows(user,chat.get("id").asString,chat.get("version").asLong,rows)
    val started=JsonInput.objectFrom(source.historyRoute(user,"POST","/api/history/export","{}".toByteArray())!!.body.toByteArray())
    val text=source.historyBackup(user,started.get("id").asString)
    for(failAt in 1..14) {
        val data=mutableMapOf<String,JsonObject>();val existing=UUID.randomUUID().toString()
        data["projects"]=JsonObject().apply { add("ids",JsonArray().apply { add(existing) }) }
        data["project.$existing"]=JsonObject().apply { addProperty("id",existing);addProperty("title","Existing");add("files",JsonArray()) }
        val before=data.mapValues { it.value.deepCopy() };var writes=0
        val read={ _:String,name:String -> data[name]?.deepCopy() }
        val names={ _:String -> data.keys.toList() }
        val write={ _:String,name:String,value:JsonObject -> if(++writes==failAt)error("Injected disk failure") else { data[name]=value.deepCopy();Unit } }
        val remove={ _:String,name:String -> data.remove(name);Unit }
        val journal=HistoryJournal(names,read,write,remove);journal.prepare(user)
        val archive=PagedChatArchive(read,write,remove,{ 1000L });val projects=ProjectCatalog(read,write,remove,{ 1000L })
        val importer=HistoryImport(UserWorkspace(),archive,projects,journal,read,write)
        val result=runCatching { importer.restore(user,text) }
        // A new process runs the same recovery before it can expose any metadata.
        HistoryJournal(names,read,{ _,name,value -> data[name]=value.deepCopy();Unit },remove).prepare(user)
        check(data["project.$existing"]==before["project.$existing"])
        if(result.isFailure)check(data==before) { "Failure $failAt left visible import data: ${data.keys}" }
        else check(data.keys.count { it.endsWith(".meta") }==1)
        check(data.keys.none { it.startsWith("import.") })
    }
    val data=mutableMapOf<String,JsonObject>();val id=UUID.randomUUID().toString();val journalId="import.${UUID.randomUUID()}"
    data[journalId]=JsonObject().apply { addProperty("phase","staged");add("chats",JsonArray().apply { add(id) });add("projects",JsonArray()) }
    data["$id.meta"]=chat;data["$id.record.${UUID.randomUUID()}"]=rows[0]
    val names={ _:String -> data.keys.toList() };val read={ _:String,name:String -> data[name]?.deepCopy() }
    var failRemoval=true;val remove={ _:String,name:String -> if(failRemoval)error("Disk still unavailable") else { data.remove(name);Unit } }
    val recovery=HistoryJournal(names,read,{ _,name,value -> data[name]=value.deepCopy();Unit },remove)
    check(runCatching { recovery.prepare(user) }.isFailure);check(data.containsKey(journalId))
    failRemoval=false;recovery.prepare(user);check(data.isEmpty())
    println("History atomic checks passed: failure injected at 14 commit boundaries, original project preserved, exact rollback/restart recovery, retry after failed cleanup")
}
