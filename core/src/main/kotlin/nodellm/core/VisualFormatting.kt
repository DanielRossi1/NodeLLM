package nodellm.core

/** Small canonical examples are sent only with an explicit drawing request; the system prompt keeps a short pointer. */
object VisualFormatting {
    /** A narrow presentation hint for explicit drawing requests, never quoted tool results or code requests. */
    fun kind(request: String): String? {
        val text = request.take(240).lowercase()
        if (Regex("\\b(code|codeblock|codice|syntax|sintassi|json|xml|xsd)\\b").containsMatchIn(text)) return null
        if (Regex("\\b(write|scrivi|scrivimi|generate|genera|crea|create|show|mostra|fammi|make)\\b.{0,60}\\b(program|programma|script|function|funzione)\\b")
            .containsMatchIn(text)) return null
        val verb = Regex("\\b(draw|plot|make|create|show|disegna|disegnami|traccia|crea|fammi|mostra|mostrami|rappresenta)\\b").find(text) ?: return null
        val noun = Regex("\\b(chart|graph|plot|grafico|grafici|diagram|diagramma|schema|flowchart)\\b").find(text, verb.range.first) ?: return null
        if (noun.range.first - verb.range.last > 100) return null
        val diagram = noun.value in setOf("diagram", "diagramma", "schema", "flowchart")
        return if (diagram) "diagram" else "chart"
    }
    fun hint(request: String): String {
        val kind = kind(request) ?: return ""
        val diagram = kind == "diagram"
        return "Current drawing request: return a completed ```$kind JSON block using the supplied " +
            (if (diagram) "steps and connections. Use a JSON object with nodes (id, label) and edges (from, to), not an array of strings. " +
                "The supplied steps suffice; no software environment or style preferences are needed." else "labels, numbers and units. Use x and series with name/values. Choose colors yourself; trends over time use line charts.") +
            " Do the requested drawing, not a menu asking what to do. Ask via user.ask only if indispensable data are actually absent. " +
            "Example:\n```$kind\n${if (diagram) EXAMPLE_DIAGRAM else EXAMPLE_CHART}\n```\n${TurnTail.LANGUAGE}"
    }
    private const val EXAMPLE_CHART = "{\"type\":\"bar\",\"title\":\"Example\",\"x\":[\"A\",\"B\"],\"series\":[{\"name\":\"Value\",\"values\":[2,3]}],\"unit\":\"\"}"
    private const val EXAMPLE_DIAGRAM = "{\"nodes\":[{\"id\":\"a\",\"label\":\"Start\"},{\"id\":\"b\",\"label\":\"End\"}],\"edges\":[{\"from\":\"a\",\"to\":\"b\"}]}"
    /** Always in the system prompt: names the two fenced formats and their keys, without the full examples. */
    const val POINTER = "Charts and diagrams are built-in tools when offered (chart.create, diagram.create), otherwise fenced JSON blocks, never Python, HTML or a promise to draw later: ```chart with type (bar, line or pie), " +
        "title, x, series[{name, values}], unit; ```diagram with nodes[{id, label}] and edges[{from, to}]. Use valid JSON and the user's actual values; " +
        "copy a supplied unit verbatim; use null for missing values and never invent measurements."
}
