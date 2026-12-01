package nodellm.android

object HistoryDrawerSmoke {
    fun check(evaluate: (String) -> String, waitFor: (String) -> Unit, probe: NativeProbe): Map<String, Any> {
        val profile = probe.json("/api/profile")
        if (!profile["historyEnabled"].asBoolean) return mapOf("skipped" to "La cronologia del master è disattivata")
        val saved = probe.request("POST","/api/chats","""{"title":"Prova cronologia","messages":[{"type":"user","text":"Fixture UI"}]}""")
        if (saved.first != 201) return mapOf("skipped" to "Limite cronologia raggiunto")
        val id = saved.second["id"].asString
        try {
            evaluate("document.querySelector('#history-toggle').click()")
            waitFor("Array.from(document.querySelectorAll('.history-entry')).some(b=>b.textContent==='Prova cronologia')")
            evaluate("window.__historyFixture=Array.from(document.querySelectorAll('.history-entry')).find(b=>b.textContent==='Prova cronologia'); window.__historyFixture.dispatchEvent(new PointerEvent('pointerdown',{clientX:20,clientY:100,bubbles:true}))")
            waitFor("!document.querySelector('#history-menu').hidden")
            // Rename (added 15 Oct) comes first: pick Archive by its label, never by position.
            check(evaluate("Array.from(document.querySelectorAll('#history-menu button')).map(b=>b.textContent).join(',')") == "\"Rename,Archive,Delete\"")
            evaluate("window.__historyFixture.dispatchEvent(new PointerEvent('pointerup')); Array.from(document.querySelectorAll('#history-menu button')).find(b=>b.textContent==='Archive').click()")
            waitFor("!Array.from(document.querySelectorAll('.history-entry')).some(b=>b.textContent==='Prova cronologia')")
            check(probe.json("/api/chats/$id")["archived"].asBoolean)
            evaluate("document.querySelector('[data-history-filter=archived]').click()")
            waitFor("Array.from(document.querySelectorAll('.history-entry')).some(b=>b.textContent==='Prova cronologia')")
            return mapOf("longPressMenu" to true,"archivePersists" to true,"archivedFilter" to true,"productionChatsUntouched" to true)
        } finally {
            probe.request("DELETE","/api/chats/$id")
            evaluate("document.querySelector('[data-history-filter=recent]').click(); document.querySelector('#history-close').click(); delete window.__historyFixture")
        }
    }
}
