package nodellm.gateway

import com.google.gson.JsonObject
import java.security.MessageDigest
import java.util.UUID

internal class HistoryBusy : RuntimeException("A history transfer is already active. Finish or cancel it, or retry after 10 minutes.")
internal class HistoryOffset : RuntimeException("Transfer offset changed. Restart the transfer.")

/** In-memory transport only; no model admission. Expiry, bytes and concurrent buffers are bounded: two client buffers
 *  plus one for the master, which client transfers (even abandoned ones awaiting expiry) can never take. */
internal class HistoryTransfers(private val export: (String,String?,Boolean)->String,private val restore: (String,String)->JsonObject,
                                private val now: ()->Long = System::currentTimeMillis) {
    private data class Entry(val owner: String,val mode: String,val total: Int,val digest: String,val text: StringBuilder,
                             val created: Long,var receivedBytes: Int=0,var result: JsonObject?=null,val master: Boolean=false)
    private val entries=mutableMapOf<String,Entry>()
    @Synchronized fun begin(user: String,mode: String,total: Int=0,digest: String="",family: String?=null,versionOnly: Boolean=false,master: Boolean=false): JsonObject {
        entries.entries.removeAll { now()-it.value.created>600000 }
        // A committed import only keeps its result for an idempotent retry of the commit: it holds no buffer, so it blocks nobody.
        val active=entries.values.filter { it.result==null }
        if(!master&&active.count { !it.master }>=2||active.any { it.owner==user })throw HistoryBusy()
        require(mode in setOf("export","import"))
        val content=if(mode=="export")export(user,family,versionOnly) else ""
        val count=if(mode=="export")utf8Length(content) else total
        if(count>HistoryFormat.MAX_BYTES)throw HistoryLimit("Backups are limited to 16 MiB.")
        require(count>0);val hash=if(mode=="export")sha(content) else digest.also { require(it.matches(Regex("[a-f0-9]{64}"))) }
        val id=UUID.randomUUID().toString();entries[id]=Entry(user,mode,count,hash,StringBuilder(content),now(),master=master)
        return JsonObject().apply { addProperty("id",id);addProperty("bytes",count);addProperty("sha256",hash);addProperty("characters",content.length) }
    }
    private fun entry(user: String,id: String): Entry {
        val entry=entries[id]?.takeIf { it.owner==user }?:throw NoSuchElementException("Transfer unavailable")
        if(now()-entry.created>600000) { entries.remove(id);throw NoSuchElementException("Transfer expired") }
        return entry
    }
    @Synchronized fun chunk(user: String,id: String,offset: Int): JsonObject {
        val entry=entry(user,id);require(entry.mode=="export"&&offset in 0..entry.text.length)
        require(offset==0||offset==entry.text.length||!entry.text[offset-1].isHighSurrogate()||!entry.text[offset].isLowSurrogate())
        var end=minOf(entry.text.length,offset+6000)
        if(end<entry.text.length&&end>offset&&entry.text[end-1].isHighSurrogate())end--
        return JsonObject().apply { addProperty("text",entry.text.substring(offset,end));addProperty("next",end);addProperty("done",end==entry.text.length) }
    }
    @Synchronized fun append(user: String,id: String,offset: Int,text: String): JsonObject {
        val entry=entry(user,id);require(entry.mode=="import"&&entry.result==null&&text.length in 1..6000)
        if(offset!=entry.text.length)throw HistoryOffset()
        // UTF-8 bytes are counted only once per chunk. Do not scan the whole growing buffer.
        val bytes=text.toByteArray().size
        if(entry.receivedBytes.toLong()+bytes>entry.total)throw HistoryLimit("Transfer exceeds its declared size.")
        entry.text.append(text);entry.receivedBytes+=bytes
        return JsonObject().apply { addProperty("next",entry.text.length) }
    }
    @Synchronized fun commit(user: String,id: String): JsonObject {
        val entry=entry(user,id);require(entry.mode=="import")
        entry.result?.let { return it.deepCopy() }
        val text=entry.text.toString();require(utf8Length(text)==entry.total&&sha(text)==entry.digest) { "Backup checksum or size mismatch" }
        return restore(user,text).also { entry.result=it.deepCopy();entry.text.setLength(0) }
    }
    @Synchronized fun text(user: String,id: String): String = entry(user,id).also { require(it.mode=="export") }.text.toString()
    @Synchronized fun delete(user: String,id: String) { entry(user,id);entries.remove(id) }
    /** Streams the text through the digest in small pieces (never splitting a surrogate pair): no second copy of a 16 MiB backup. */
    private fun sha(text: String): String {
        val digest=MessageDigest.getInstance("SHA-256");var at=0
        while(at<text.length) {
            var end=minOf(text.length,at+8192)
            if(end<text.length&&text[end-1].isHighSurrogate())end--
            digest.update(text.substring(at,end).toByteArray());at=end
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt()and 255) }
    }
    private fun utf8Length(text: String): Int {
        var bytes=0L;var i=0
        while(i<text.length) {
            val c=text[i]
            bytes+=when { c.code<0x80->1; c.code<0x800->2; c.isHighSurrogate()&&i+1<text.length&&text[i+1].isLowSurrogate()->{ i++;4 }; c.isSurrogate()->1; else->3 } // a lone surrogate encodes as '?'
            i++
        }
        return bytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}
