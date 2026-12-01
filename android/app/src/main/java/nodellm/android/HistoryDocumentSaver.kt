package nodellm.android

import android.app.Activity
import android.content.Intent
import android.provider.DocumentsContract
import nodellm.gateway.Reply
import java.util.concurrent.Executors

/** SAF creates a user-chosen document. No storage permissions or arbitrary native file paths. */
internal class HistoryDocumentSaver(private val activity: Activity,private val node: NodeRuntime) {
    private val worker=Executors.newSingleThreadExecutor { Thread(it,"nodellm-history-save").apply { isDaemon=true } }
    private var text: String?=null
    private var complete: ((Reply)->Unit)?=null
    private var closed=false
    val requestCode=14
    fun save(transfer: String,done: (Reply)->Unit) {
        if(closed||complete!=null) { done(Reply.error(409,"SAVE_BUSY","Finish the current save first."));return }
        complete=done
        worker.execute {
            val content=runCatching { node.workspace.historyBackup(node.master.userId,transfer) }
            activity.runOnUiThread {
                if(closed)return@runOnUiThread
                content.onSuccess {
                    text=it
                    runCatching { activity.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json")
                        .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"nodellm-history-${java.time.LocalDate.now()}-${transfer.take(8)}.json"),requestCode) }
                        .onFailure { finish(Reply.error(503,"SAVE_UNAVAILABLE","Could not open the document picker.")) }
                }.onFailure { finish(Reply.error(404,"EXPORT_UNAVAILABLE","Export expired or unavailable. Export again.")) }
            }
        }
    }
    fun result(result: Int,data: Intent?) {
        if(complete==null)return CreatedDocuments.discard(activity,worker,result,data)
        val uri=data?.data;val content=text
        if(result!=Activity.RESULT_OK||uri==null||content==null) { CreatedDocuments.discard(activity,worker,result,data);finish(Reply.json(200,mapOf("saved" to false)));return }
        text=null
        worker.execute {
            val reply=try {
                val output=activity.contentResolver.openOutputStream(uri,"wt")?:error("Document unavailable")
                output.bufferedWriter(Charsets.UTF_8).use { it.write(content) }
                Reply.json(200,mapOf("saved" to true))
            } catch(_: Exception) {
                runCatching { DocumentsContract.deleteDocument(activity.contentResolver,uri) }
                Reply.error(503,"SAVE_FAILED","Could not write the backup. Check storage and export again.")
            }
            activity.runOnUiThread { finish(reply) }
        }
    }
    private fun finish(reply: Reply) { text=null;val done=complete;complete=null;done?.invoke(reply) }
    fun close() { closed=true;finish(Reply.error(503,"SAVE_CLOSED","Save interrupted. Export again."));worker.shutdown() }
}
