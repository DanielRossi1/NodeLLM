package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import nodellm.core.Identity
import nodellm.core.ModelTool

/** Built-in visual tools: the broker validates the data and returns the canonical block the UI already renders. */
object ChartTool : NodeTool {
    override val definition = ToolDefinition(NAME, "Create chart", true, "Validates chart data; read-only, saves no file")
    override val schema = ModelTool(NAME, "Validate numeric chart data and return the canonical chart block to include unchanged in the final answer. Use only supplied values; never invent data. The chart type is bar, line or pie; x labels are at most 60; series at most six, each with one number or null per label; pie has exactly one series.",
        "data", "One JSON object as text: type bar|line|pie, title, x labels, series with name and values (numbers or null), optional unit.")
    override val readOnly = true
    override fun validate(arguments: Map<String, String>) { canonical(arguments) }
    override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
        val block = canonical(arguments)
        return ToolExecution(block, metadata = mapOf("kind" to "chart", "contentTrusted" to false), modelOutput = block)
    }
    const val NAME = "chart.create"
    private fun canonical(arguments: Map<String, String>): String {
        require(arguments.keys == setOf("data")) { "chart.create takes only data" }
        val raw = arguments.getValue("data"); require(raw.length in 1..4096) { "data must be one JSON object up to 4096 characters" }
        val spec = ModelJson.parse(raw).takeIf { it.isJsonObject }?.asJsonObject ?: throw IllegalArgumentException("data must be a JSON object")
        require(spec.entrySet().all { it.key in setOf("type", "title", "x", "series", "unit") }) { "chart data has an unsupported field" }
        val type = spec.string("type"); require(type in setOf("bar", "line", "pie")) { "type must be bar, line or pie" }
        val title = spec.optionalString("title", 120)
        val unit = spec.optionalString("unit", 64)
        val labels = spec.array("x"); require(labels.size() in 1..60) { "x needs 1 to 60 labels" }
        val x = JsonArray(); labels.forEach { x.add(JsonPrimitive(text(it, 40, "x labels must be short text"))) }
        val rawSeries = spec.array("series"); require(rawSeries.size() in 1..6) { "series needs 1 to 6 entries" }
        val series = JsonArray(); val clean = mutableListOf<JsonArray>()
        rawSeries.forEachIndexed { index, item ->
            val entry = item.takeIf { it.isJsonObject }?.asJsonObject ?: throw IllegalArgumentException("series entries must be objects")
            require(entry.entrySet().all { it.key in setOf("name", "values") }) { "series entries take only name and values" }
            val values = entry.array("values"); require(values.size() == labels.size()) { "series ${index + 1} needs one value per label" }
            val cleanValues = JsonArray(); values.forEach { value ->
                if (value.isJsonNull) cleanValues.add(com.google.gson.JsonNull.INSTANCE)
                else {
                    require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber) { "values must be numbers or null" }
                    val number = value.asDouble; require(number.isFinite() && (number == 0.0 || kotlin.math.abs(number) in 1e-100..1e100)) { "values exceed the supported numerical range" }
                    cleanValues.add(value.deepCopy())
                }
            }
            clean += cleanValues
            val out = JsonObject(); out.addProperty("name", entry.optionalString("name", 40).ifBlank { "Series ${index + 1}" }); out.add("values", cleanValues); series.add(out)
        }
        if (type == "pie") require(series.size() == 1 && labels.size() <= 8 && clean.single().all { it.isJsonNull || it.asDouble >= 0 }) { "a pie needs one series of at most 8 non-negative values" }
        val canonical = JsonObject(); canonical.addProperty("type", type); canonical.addProperty("title", title); canonical.add("x", x); canonical.add("series", series); canonical.addProperty("unit", unit)
        return "```chart\n${canonical}\n```"
    }
}

object DiagramTool : NodeTool {
    override val definition = ToolDefinition(NAME, "Create diagram", true, "Validates diagram data; read-only, saves no file")
    override val schema = ModelTool(NAME, "Validate diagram steps and connections and return the canonical diagram block to include unchanged in the final answer. Diagram nodes are at most 40, with unique ids and labels up to 60 characters; shape is box, round or diamond; edges use from and to; direction is TB or LR; aim for 3 to 12 readable nodes.",
        "data", "One JSON object as text: title, optional direction TB|LR, nodes with id/label/shape, edges with from/to and optional label.")
    override val readOnly = true
    override fun validate(arguments: Map<String, String>) { canonical(arguments) }
    override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
        val block = canonical(arguments)
        return ToolExecution(block, metadata = mapOf("kind" to "diagram", "contentTrusted" to false), modelOutput = block)
    }
    const val NAME = "diagram.create"
    private fun canonical(arguments: Map<String, String>): String {
        require(arguments.keys == setOf("data")) { "diagram.create takes only data" }
        val raw = arguments.getValue("data"); require(raw.length in 1..4096) { "data must be one JSON object up to 4096 characters" }
        val spec = ModelJson.parse(raw).takeIf { it.isJsonObject }?.asJsonObject ?: throw IllegalArgumentException("data must be a JSON object")
        require(spec.entrySet().all { it.key in setOf("title", "direction", "nodes", "edges") }) { "diagram data has an unsupported field" }
        val title = spec.optionalString("title", 120)
        val direction = spec.optionalString("direction", 2).ifBlank { "TB" }; require(direction in setOf("TB", "LR")) { "direction must be TB or LR" }
        val rawNodes = spec.array("nodes"); require(rawNodes.size() in 1..40) { "nodes needs 1 to 40 entries" }
        val nodes = JsonArray(); val ids = mutableSetOf<String>()
        rawNodes.forEach { item ->
            val entry = item.takeIf { it.isJsonObject }?.asJsonObject ?: throw IllegalArgumentException("nodes must be objects")
            require(entry.entrySet().all { it.key in setOf("id", "label", "shape") }) { "nodes take only id, label and shape" }
            val id = entry.string("id"); require(id.matches(Regex("[A-Za-z0-9_-]{1,48}")) && ids.add(id)) { "every node needs a unique short id" }
            val shape = entry.optionalString("shape", 16).ifBlank { "box" }; require(shape in setOf("box", "round", "diamond")) { "shape must be box, round or diamond" }
            val node = JsonObject(); node.addProperty("id", id); node.addProperty("label", entry.optionalString("label", 60).ifBlank { id }); node.addProperty("shape", shape); nodes.add(node)
        }
        val rawEdges = if (spec.has("edges")) spec.array("edges") else JsonArray(); require(rawEdges.size() <= 80) { "edges needs at most 80 entries" }
        val edges = JsonArray(); rawEdges.forEach { item ->
            val entry = item.takeIf { it.isJsonObject }?.asJsonObject ?: throw IllegalArgumentException("edges must be objects")
            require(entry.entrySet().all { it.key in setOf("from", "to", "label") }) { "edges take only from, to and label" }
            val from = entry.string("from"); val to = entry.string("to"); require(from in ids && to in ids) { "edges must connect existing node ids" }
            val edge = JsonObject(); edge.addProperty("from", from); edge.addProperty("to", to); edge.addProperty("label", entry.optionalString("label", 80)); edges.add(edge)
        }
        val canonical = JsonObject(); canonical.addProperty("title", title); canonical.addProperty("direction", direction); canonical.add("nodes", nodes); canonical.add("edges", edges)
        return "```diagram\n${canonical}\n```"
    }
}

private fun JsonObject.string(key: String): String {
    val value = get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString } ?: throw IllegalArgumentException("$key must be text")
    return value.asString
}
private fun JsonObject.optionalString(key: String, max: Int): String {
    val value = get(key) ?: return ""; require(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "$key must be text" }
    return value.asString.also { require(it.length <= max) { "$key is too long" } }
}
private fun JsonObject.array(key: String): JsonArray = get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: throw IllegalArgumentException("$key must be an array")
private fun text(value: JsonElement, max: Int, message: String): String {
    require(value.isJsonPrimitive && value.asJsonPrimitive.isString) { message }; return value.asString.also { require(it.length <= max) { message } }
}
