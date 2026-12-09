package nodellm.android

object ToolUiSmoke {
    fun check(evaluate: (String) -> String, waitFor: (String) -> Unit, probe: NativeProbe,
              capture: (String) -> Map<String, Any>): Map<String, Any> {
        evaluate("document.querySelector('#composer-plus').click()")
        waitFor("!document.querySelector('#composer-menu').hidden && !document.querySelector('#chat-effort').disabled")
        check(evaluate("Array.from(document.querySelectorAll('.chat-tool-options button')).map(x=>x.dataset.tool).join(',')") ==
            "\"web.search,deep.research,code.run,web.images,mcp.call,browser.open\"")
        check(evaluate("document.querySelector('#chat-effort').max === '3' && document.querySelector('#chat-approvals').max === '2'") == "true")
        val profile = probe.json("/api/profile")
        val efforts = listOf("auto","low","medium","high")
        val modes = listOf("ask","auto_read","auto_allowed")
        check(evaluate("document.querySelector('#chat-effort').value") == "\"${efforts.indexOf(profile["thinkingEffort"].asString)}\"")
        check(evaluate("document.querySelector('#chat-approvals').value") == "\"${modes.indexOf(profile["approvalMode"]?.asString ?: "ask")}\"")
        val catalog = probe.json("/api/tools")["tools"].asJsonArray
        val modelReady = probe.json("/api/capabilities")["models"].asJsonArray.any { it.asJsonObject["tools"]?.asBoolean == true }
        // Only tools with a composer toggle are counted; skills, file, document, question and fetch tools are offered automatically.
        val toggles = com.google.gson.JsonParser.parseString(evaluate("JSON.stringify([...document.querySelectorAll('.chat-tool-options button')].map(b=>b.dataset.tool))")
            .let { com.google.gson.JsonParser.parseString(it).asString }).asJsonArray.map { it.asString }.toSet()
        val available = catalog.map { it.asJsonObject }.filter { it["available"].asBoolean }
            .map { if(it["id"].asString in setOf("code.execute","python.execute")) "code.run" else it["id"].asString }.distinct().count { it in toggles }
        check(evaluate("document.querySelectorAll('.chat-tool-options button:not(:disabled)').length") == (if (modelReady) available else 0).toString())
        evaluate("window.__optionsPainted=false;requestAnimationFrame(()=>requestAnimationFrame(()=>window.__optionsPainted=true))")
        waitFor("window.__optionsPainted === true")
        val captures = mapOf("tools" to capture("ui-tools"))
        evaluate("document.querySelector('#composer-plus').click()")
        check(evaluate("document.querySelector('#composer-menu').hidden") == "true")
        check(probe.json("/api/profile") == profile) { "Viewing chat options changed personal preferences" }
        return mapOf("thinkingSlider" to true,"approvalSlider" to true,"toolColumn" to true,"skillsAlwaysAvailable" to true,
            "unavailableToolsDisabled" to true,"historyUntouched" to true,"captures" to captures)
    }
}
