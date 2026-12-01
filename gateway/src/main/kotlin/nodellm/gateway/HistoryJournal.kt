package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.util.UUID

/** Only generated IDs are journalled. Recovery never restores snapshots over newer user data. */
internal class HistoryJournal(private val names: (String)->List<String>,private val read: (String,String)->JsonObject?,
                              private val write: (String,String,JsonObject)->Unit,private val remove: (String,String)->Unit) {
    private val prepared=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    fun prepare(user: String) {
        if(user in prepared)return
        recover(user);prepared.add(user)
    }
    fun begin(user: String,chats: List<String>,projects: List<String>): String {
        val name="import.${UUID.randomUUID()}"
        write(user,name,JsonObject().apply {
            addProperty("phase","staged");add("chats",JsonArray().apply { chats.forEach(::add) });add("projects",JsonArray().apply { projects.forEach(::add) })
        });return name
    }
    fun commit(user: String,name: String) {
        val journal=read(user,name)?:error("Import journal unavailable")
        journal.addProperty("phase","committed");write(user,name,journal)
        runCatching { remove(user,name) }
    }
    fun failed(user: String) { prepared.remove(user);prepare(user) }
    private fun recover(user: String) {
        for(name in names(user).filter { it.startsWith("import.") }) {
            require(UUID.fromString(name.removePrefix("import.")).toString()==name.removePrefix("import."))
            val journal=read(user,name)
            if(journal==null) { remove(user,name);continue }
            HistoryFormat.keys(journal,setOf("phase","chats","projects"))
            fun ids(key: String,max: Int): List<String> {
                val list=journal.getAsJsonArray(key);require(list.size()<=max)
                return list.map { it.asString.also { id -> require(UUID.fromString(id).toString()==id) } }
            }
            val chats=ids("chats",100);val projects=ids("projects",32)
            val phase=HistoryFormat.text(journal,"phase",16);require(phase in setOf("staged","committed"))
            if(phase=="staged") {
                val index=read(user,"projects")
                if(index!=null) {
                    val kept=index.getAsJsonArray("ids").filter { it.asString !in projects }
                    index.add("ids",JsonArray().apply { kept.forEach(::add) });write(user,"projects",index)
                }
                names(user).filter { key -> chats.any { key=="$it.meta"||key.startsWith("$it.record.") }||projects.any { key=="project.$it"||key=="project.$it.history"||key.startsWith("project.$it.file.") } }
                    .forEach { remove(user,it) }
            }
            remove(user,name)
        }
    }
}
