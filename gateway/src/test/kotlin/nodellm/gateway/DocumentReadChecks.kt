package nodellm.gateway

import java.nio.file.Files
import java.util.concurrent.Executor

fun main() {
    val root=Files.createTempDirectory("document-read").toFile()
    try {
        val store=AttachmentStore(root);val service=Attachments(store,executor=Executor { it.run() })
        val text="a".repeat(3999)+"😀"+"b".repeat(5000);val bytes=text.toByteArray()
        val meta=store.create("a","data.txt",bytes.size.toLong(),null);store.append("a",meta.id,0,bytes);service.complete("a",meta.id)
        fun read(owner: String,offset: String)=JsonInput.objectFrom(DocumentReadTool.read(store,owner,mapOf("id" to meta.id,"offset" to offset)).output.toByteArray())
        val first=read("a","0");check(first.get("text").asString.startsWith("aaa") && first.get("nextOffset").asInt in 1..3999)
        val second=read("a","3999");check(second.get("text").asString.startsWith("😀") && second.get("text").asString.length<=4000)
        var cursor=0;val reconstructed=StringBuilder()
        do {
            val output=DocumentReadTool.read(store,"a",mapOf("id" to meta.id,"offset" to cursor.toString())).output
            check(output.length<=ToolText.MODEL_CHARACTERS)
            val page=JsonInput.objectFrom(output.toByteArray());reconstructed.append(page.get("text").asString)
            cursor=if(page.has("nextOffset"))page.get("nextOffset").asInt else text.length
        } while(cursor<text.length)
        check(reconstructed.toString()==text) { "Every character must reach the model, without a gap at the delivery limit" }
        val escaped="<>&\"\t😀".repeat(900);cursor=0;val escapedResult=StringBuilder()
        do { val page=ToolText.slice(escaped,cursor);check(page.length<=4096);val json=JsonInput.objectFrom(page.toByteArray());escapedResult.append(json.get("text").asString);cursor=json.get("nextOffset")?.asInt ?: escaped.length } while(cursor<escaped.length)
        check(escapedResult.toString()==escaped)
        val end=read("a",text.length.toString());check(end.get("text").asString=="" && !end.has("nextOffset"))
        check(runCatching { read("other","0") }.isFailure)
        check(runCatching { read("a","999999") }.isFailure && runCatching { read("a","-1") }.isFailure)
        check(store.delete("a",meta.id));check(runCatching { read("a","0") }.isFailure)
        println("Document reads passed: bounded prepared text, owner isolation, explicit offsets, intact Unicode, end marker and deletion")
    } finally { root.deleteRecursively() }
}
