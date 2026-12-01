package nodellm.android

object RenderingSmoke {
    fun check(evaluate: (String)->String, waitFor: (String)->Unit): Map<String,Any> {
        evaluate("""import('https://nodellm.local/message-renderer.js').then(m=>{
            const root=document.createElement('div'); root.id='rendering-fixture'; document.querySelector('#messages').append(root);
            m.update(root,{type:'assistant',text:'<think>Verifico il risultato</think># Result\n**Sicuro** e *corsivo* ~~rimosso~~\n> Citazione\n- padre\n  - figlio\n\n| Name | Valore |\n| :--- | ---: |\n| risposta | 42 |\n```js\nprint(6 * 7)\n```\n<img src=x onerror=alert(1)>',complete:true});
            window.__rendererReady=true;
        })""")
        waitFor("window.__rendererReady === true")
        try {
            check(evaluate("document.querySelectorAll('#rendering-fixture img, #rendering-fixture script').length") == "0")
            check(evaluate("document.querySelector('#rendering-fixture .reasoning').textContent.includes('Verifico') && document.querySelector('#rendering-fixture .answer h2').textContent === 'Result'") == "true")
            check(evaluate("!!document.querySelector('#rendering-fixture table th[scope=col]') && !!document.querySelector('#rendering-fixture li ul li') && !!document.querySelector('#rendering-fixture blockquote') && !!document.querySelector('#rendering-fixture em') && !!document.querySelector('#rendering-fixture del')") == "true")
            evaluate("Object.defineProperty(navigator,'clipboard',{configurable:true,value:{writeText:async text=>{window.__fixtureCopied=text;}}});document.querySelector('#rendering-fixture .code-copy').click()")
            waitFor("window.__fixtureCopied !== undefined")
            check(evaluate("window.__fixtureCopied") == "\"print(6 * 7)\"")
            evaluate("document.querySelector('#rendering-fixture .reasoning summary').click()")
            check(evaluate("document.querySelector('#rendering-fixture .reasoning').open") == "true")
            return mapOf("markdown" to true,"tablesQuotesNestedLists" to true,"literalHtml" to true,"reasoningSeparated" to true,"codeCopyApiMocked" to true,"systemClipboardUntouched" to true)
        } finally { evaluate("document.querySelector('#rendering-fixture').remove();delete navigator.clipboard;delete window.__fixtureCopied;delete window.__rendererReady") }
    }
}
