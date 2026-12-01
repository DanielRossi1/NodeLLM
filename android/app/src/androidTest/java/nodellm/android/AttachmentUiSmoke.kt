package nodellm.android

import java.util.UUID

/** Real file input events and native base64 chunks; no OS file picker or production document touched. */
object AttachmentUiSmoke {
    fun check(evaluate: (String)->String,waitFor: (String)->Unit,probe: NativeProbe): Map<String,Any> {
        val name="fixture-${UUID.randomUUID()}.txt"
        var id: String?=null
        try {
            evaluate("""(() => {
                const data=new DataTransfer();data.items.add(new File(['Documento di prova. Budget 1200 euro.\n'.repeat(1800)],'$name',{type:'text/plain'}));
                const input=document.querySelector('#attachment-file');input.files=data.files;input.dispatchEvent(new Event('change'));
            })()""")
            waitFor("document.querySelector('#attachment-draft').textContent.includes('Ready')")
            val fixture=probe.json("/api/attachments")["attachments"].asJsonArray.map { it.asJsonObject }.single { it["name"].asString==name }
            id=fixture["id"].asString
            check(fixture["bytes"].asLong>49152 && fixture["state"].asString=="READY" && fixture["usable"].asBoolean)
            check(evaluate("document.querySelector('#attachment-draft').textContent.includes('$name')") == "true")
            evaluate("document.querySelector('#attachment-draft button').click()")
            waitFor("document.querySelector('#attachment-draft').hidden")
            val deadline=System.nanoTime()+5_000_000_000L
            while(probe.request("GET","/api/attachments/$id").first!=404) { check(System.nanoTime()<deadline);Thread.sleep(100) }
            return mapOf("fileInputFixture" to true,"nativeUploadAbove48KiB" to true,"readyChip" to true,
                "removeDeletesOwnedFixture" to true,"osFilePickerNotTested" to true)
        } finally {
            evaluate("import('https://nodellm.local/chat-attachments.js').then(m=>m.reset())")
            if(id!=null)probe.request("DELETE","/api/attachments/$id")
        }
    }
}
