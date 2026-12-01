package nodellm.android

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Calls the page's own native.js module (absolute URL: evaluateJavascript has no base URL), i.e. the production master channel, from a test. */
class NativeProbe(private val evaluate: (String) -> String, private val waitFor: (String) -> Unit) {
    private var sequence = 0

    /** Returns the HTTP-like status and the parsed JSON body of a native request. */
    fun request(method: String, path: String, body: String = ""): Pair<Int, JsonObject> {
        val reply = run("m.request(${quote(method)}, ${quote(path)}, ${quote(body)})")
        return reply["status"].asInt to JsonParser.parseString(reply["body"].asString).asJsonObject
    }

    fun json(path: String): JsonObject = request("GET", path).also { check(it.first == 200) { "GET $path: ${it.first}" } }.second

    /** Submits a short master job and follows it over the push channel; returns deltas and final text. */
    fun stream(prompt: String, tokens: Int): JsonObject = run("""(async () => {
        const body = JSON.stringify({ messages: [{ role: 'user', content: ${quote(prompt)} }], parameters: { temperature: 0, maximumTokens: $tokens } });
        const admitted = await m.request('POST', '/api/jobs', body);
        if (admitted.status !== 202) throw new Error('admission ' + admitted.status + ' ' + admitted.body);
        const id = JSON.parse(admitted.body).id; const deltas = []; let text = '';
        const end = await m.watch(id, delta => { deltas.push(delta.state); text += delta.text || ''; });
        const final = JSON.parse((await m.request('GET', '/api/jobs/' + id)).body);
        return { state: end.state, deltas: deltas.length, streamed: text, output: final.output };
    })()""")

    private fun run(expression: String): JsonObject {
        val key = "__nativeProbe${++sequence}"
        evaluate("""import('https://nodellm.local/native.js').then(m => $expression).then(value => { window.$key = JSON.stringify({ ok: true, value }); },
            error => { window.$key = JSON.stringify({ ok: false, value: String(error && error.message) }); }); true""")
        waitFor("window.$key !== undefined")
        val result = JsonParser.parseString(JsonParser.parseString(evaluate("window.$key")).asString).asJsonObject
        evaluate("delete window.$key")
        check(result["ok"].asBoolean) { "Native probe failed: ${result["value"]}" }
        return result["value"].asJsonObject
    }

    private fun quote(value: String) = com.google.gson.Gson().toJson(value)
}
