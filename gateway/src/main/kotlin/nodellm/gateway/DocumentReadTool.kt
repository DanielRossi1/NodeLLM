package nodellm.gateway

import nodellm.core.ModelTool
private val OFFSET = Regex("[0-9]{1,7}")

/** Reads a bounded portion of prepared text belonging to the requester. Never a filesystem path. */
object DocumentReadTool {
    const val NAME="documents.read"
    val definition=ToolDefinition(NAME,"Read document",true,"Reads extracted text from your own uploaded document")
    val schema=ModelTool(NAME,"Read the next part of an uploaded document's extracted text. Use only an attachment ID supplied in the conversation. No OCR, images or binary files.",
        "id","Exact attachment UUID supplied with the document.",listOf("offset" to "Character offset as a decimal string, starting at 0. Use nextOffset from the result for another part."), types = mapOf("offset" to nodellm.core.ArgumentType.Integer(0, 9_999_999)))
    fun validate(arguments: Map<String,String>) {
        ArgumentRules.keys(arguments, setOf("id","offset"))
        ArgumentRules.require(runCatching { java.util.UUID.fromString(arguments.getValue("id")) }.isSuccess) { "id must be the exact attachment UUID supplied with the document." }
        ArgumentRules.require(arguments.getValue("offset").matches(OFFSET)) { "offset must be a decimal character offset, starting at 0." }
    }
    fun read(store: AttachmentStore,user: String,arguments: Map<String,String>): ToolExecution {
        validate(arguments)
        val id=arguments.getValue("id");val meta=store.get(user,id) ?: throw IllegalArgumentException("Document unavailable")
        require(meta.kind=="document" && meta.state=="READY" && meta.reason==null) { "Only prepared document text can be read; images and OCR are unavailable" }
        val offset=arguments.getValue("offset").toInt();val total=meta.characters ?: error("Document length unavailable")
        require(offset<=total) { "Offset exceeds the document length" }
        val content=store.prepared(user,id).bufferedReader().use { reader ->
            var skipped=0L;while(skipped<offset){val n=reader.skip(offset-skipped);check(n>0) { "Document changed or is incomplete" };skipped+=n}
            val buffer=CharArray(minOf(4000,total-offset));var count=0
            while(count<buffer.size){val n=reader.read(buffer,count,buffer.size-count);if(n<0)break;count+=n}
            String(buffer,0,count).let { if(it.isNotEmpty() && it.last().isHighSurrogate() && offset+it.length<total)it.dropLast(1) else it }
        }
        val output=ToolText.page(content,offset,total,mapOf("id" to id,"name" to meta.name))
        return ToolExecution(output,metadata=mapOf("contentTrusted" to false,"paged" to true))
    }
}
