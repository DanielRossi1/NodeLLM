package nodellm.android

object WorkspacePagesSmoke {
    fun check(evaluate: (String) -> String, waitFor: (String) -> Unit, probe: NativeProbe, capture: (String) -> Map<String, Any>): Map<String, Any> {
        val captures = linkedMapOf<String, Any>()
        fun painted() {
            evaluate("window.__workspaceFrameReady=false; requestAnimationFrame(()=>requestAnimationFrame(()=>window.__workspaceFrameReady=true))")
            waitFor("window.__workspaceFrameReady === true")
            check(evaluate("document.documentElement.scrollWidth <= document.documentElement.clientWidth") == "true") { "Page overflows horizontally" }
        }
        fun open(view: String, ready: String) {
            evaluate("document.querySelector('#main-nav [data-view=$view]').click()")
            waitFor(ready); painted()
            check(evaluate("document.querySelector('#content').scrollTop === 0") == "true") { "Navigation retained scroll position" }
        }
        check(evaluate("Array.from(document.querySelectorAll('#main-nav [data-view]')).map(b=>b.dataset.view).join(',')") == "\"chat,node,models,admin,profile\"")
        open("models", "!!document.querySelector('#catalog-model')")
        waitFor("document.querySelector('#catalog-model').textContent !== 'Loading…' && document.querySelector('#local-models').textContent !== ''")
        val capabilities = probe.json("/api/capabilities")
        val library = probe.json("/api/admin/models")
        if (library["models"].asJsonArray.size() > 0) {
            evaluate("document.querySelector('#local-models .model-preset').open=true")
            waitFor("!!document.querySelector('[data-model-preset]')")
            // Presence by name (input ids end with -name) plus an exact total, so an unlisted input also fails.
            // web/model-preset.js: 16 numeric fields, 4 checkboxes (automatic, streaming, automatic-threads, weights-in-ram)
            // and the 2 advanced batch sizes.
            val presetInputs = listOf("contextSize", "threads", "maximumTokens", "temperature", "topP", "topK", "minP",
                "repeatPenalty", "repeatLastN", "seed", "presencePenalty", "frequencyPenalty", "dryMultiplier", "dryBase",
                "dryAllowedLength", "dryPenaltyLastN", "automatic", "streaming", "automatic-threads", "weights-in-ram",
                "batchSize", "microBatchSize")
            val names = presetInputs.joinToString(",") { "'$it'" }
            check(evaluate("(()=>{const inputs=[...document.querySelectorAll('[data-model-preset] input')];" +
                "return [$names].every(n=>inputs.some(i=>i.id.endsWith('-'+n))) && inputs.length===${presetInputs.size}})()") == "true") {
                "Model preset inputs differ from the ${presetInputs.size} expected by name"
            }
            check(evaluate("document.querySelector('[data-model-preset] input[role=switch][id$=automatic]')?.labels?.[0]?.textContent.includes('Automatic')") == "true")
        }
        check(capabilities["models"].asJsonArray.all { it.asJsonObject.has("descriptor") })
        captures["models"] = capture("ui-models")
        open("profile", "!!document.querySelector('#history-enabled')")
        waitFor("document.querySelector('#profile-role').textContent === 'Master on this phone'")
        check(evaluate("document.querySelectorAll('[data-preference-section]').length === 4 && document.querySelector('#profile-access').hidden") == "true")
        captures["profile"] = capture("ui-profile")
        val theme = evaluate("document.documentElement.dataset.theme || 'system'")
        val stored = evaluate("localStorage.getItem('nodellm-theme')")
        evaluate("document.querySelector('[data-theme-choice=dark]').click()")
        check(evaluate("document.documentElement.dataset.theme") == "\"dark\"")
        evaluate("document.querySelector('[data-theme-choice=system]').click()")
        check(evaluate("document.documentElement.dataset.theme === undefined && localStorage.getItem('nodellm-theme') === null") == "true")
        evaluate("document.querySelector('[data-theme-choice=' + $theme + ']').click()")
        evaluate(if (stored == "null") "localStorage.removeItem('nodellm-theme')" else "localStorage.setItem('nodellm-theme',$stored)")
        open("node", "!!document.querySelector('#resource-ram')")
        waitFor("document.querySelector('#resource-ram').textContent !== '—'")
        val status = probe.json("/api/status")
        check(status["ramTotalBytes"].asLong > 0 && status["temperatures"].asJsonArray.size() > 0)
        val otherSensors=status["temperatures"].asJsonArray.count { val sensor=it.asJsonObject;sensor["id"].asString!="battery"&&sensor["category"]?.asString!="CPU" }
        check(evaluate("document.querySelector('#temperature-list').children.length") == otherSensors.toString())
        captures["node"] = capture("ui-node")
        evaluate("document.querySelector('[data-status-tab=queue]').click()")
        waitFor("!document.querySelector('#queue-panel').hidden && document.querySelector('#queue-status').textContent !== 'Loading…'")
        check(evaluate("Array.from(document.querySelectorAll('#queue-list > *')).every(x=>x.tagName==='DETAILS')") == "true")
        if (evaluate("!!document.querySelector('#queue-list summary')") == "true") {
            evaluate("document.querySelector('#queue-list summary').click()")
            waitFor("document.querySelector('#queue-list details').open")
            Thread.sleep(2200); check(evaluate("document.querySelector('#queue-list details').open") == "true")
        }
        captures["queue"] = capture("ui-queue")
        open("admin", "!!document.querySelector('#client-form')")
        waitFor("!document.querySelector('#admin-status').textContent.includes('Caricamento')")
        captures["clients"] = capture("ui-clients")
        evaluate("document.querySelector('[data-admin-tab=server]').click()")
        waitFor("!!document.querySelector('#node-port') && document.querySelector('#node-port').value !== ''")
        val node = probe.json("/api/admin/node")
        check(evaluate("document.querySelector('#node-port').value") == "\"${node["port"].asInt}\"")
        evaluate("document.querySelector('[data-node-section=network]').click()")
        painted(); captures["server"] = capture("ui-server")
        evaluate("document.querySelector('[data-node-section=priority]').click()")
        check(evaluate("document.querySelectorAll('[data-node-panel=priority] [aria-pressed=true]').length") == "2")
        painted(); captures["serverPriority"] = capture("ui-server-priority")
        evaluate("document.querySelector('[data-node-section=skills]').click()")
        waitFor("!!document.querySelector('#skill-form')")
        check(probe.json("/api/admin/skills").has("skills"))
        open("chat", "!!document.querySelector('#composer-plus')")
        evaluate("document.querySelector('#history-toggle').click()")
        waitFor("document.querySelector('#history-drawer').classList.contains('open') && !document.querySelector('#history-status').textContent.includes('Caricamento')")
        captures["history"] = capture("ui-history")
        evaluate("document.querySelector('#history-close').click()")
        check(evaluate("document.querySelector('#history-drawer').inert") == "true")
        return mapOf("fivePages" to true,"profileSections" to true,"liveResources" to true,"statusSnapshot" to status.toString(),
            "modelMetadata" to true,"localLibrary" to true,"themePreference" to true,"nativeMaster" to true,"historyDrawer" to true,"captures" to captures)
    }
}
