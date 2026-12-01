package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/** Bounded completion preflight using the same shape and identifier contract as the renderer. */
internal object VisualPresentation {
    fun hasShape(text: String, kind: String): Boolean {
        val lines = text.lines()
        for (index in lines.indices) {
            val open = Regex("^\\s*(`{3,}|~{3,})\\s*$kind(?:[ \\t]+json)?\\s*$", RegexOption.IGNORE_CASE).matchEntire(lines[index]) ?: continue
            val marker = open.groupValues[1]
            val end = (index+1 until lines.size).firstOrNull { lines[it].trim().let { value -> value.length >= marker.length && value.all { it == marker[0] } } } ?: continue
            val spec = VisualJsonInput.objectFrom(lines.subList(index+1,end).joinToString("\n")) ?: continue
            if (runCatching { if (kind == "diagram") diagram(spec) else chart(spec) }.getOrDefault(false)) return true
        }
        return false
    }
    private fun JsonElement?.array(): JsonArray? = this?.takeIf { it.isJsonArray }?.asJsonArray
    private fun JsonObject.alias(primary: String, alternate: String): JsonElement? =
        get(primary)?.takeUnless { it.isJsonNull } ?: get(alternate)
    private fun diagram(spec: JsonObject): Boolean {
        val nodes = spec.get("nodes").array() ?: return false
        if (nodes.size() !in 1..40 || nodes.any { !it.isJsonObject }) return false
        val ids = nodes.map { VisualId.text(it.asJsonObject.get("id")) ?: return false }
        if (ids.any { it.isEmpty() } || ids.distinct().size != ids.size) return false
        val raw = spec.get("edges")
        if (raw == null || raw.isJsonNull) return true
        val edges = raw.array() ?: return false
        if (edges.size() > 80) return false
        return edges.all { edge -> edge.isJsonObject && listOf("from", "to").all {
            VisualId.text(edge.asJsonObject.get(it)) in ids
        } }
    }
    private fun chart(spec: JsonObject): Boolean {
        val type = spec.get("type")
        if (type == null || !type.isJsonPrimitive || !type.asJsonPrimitive.isString || type.asString !in setOf("bar", "line", "pie")) return false
        val unit = spec.get("unit")
        if (unit != null && !unit.isJsonNull && (!unit.isJsonPrimitive || !unit.asJsonPrimitive.isString || unit.asString.length > 64)) return false
        val labels = spec.alias("x", "labels").array() ?: return false
        if (labels.size() !in 1..60) return false
        val series = if (spec.has("series")) spec.get("series").array() ?: return false else spec.get("datasets").array()
        val arrays = if (series != null) {
            if (series.size() !in 1..6) return false
            series.map { item -> if (!item.isJsonObject) return false
                item.asJsonObject.get("values").array() ?: item.asJsonObject.get("data").array() ?: return false }
        } else listOf(spec.alias("y", "values").array() ?: return false)
        if (type.asString == "pie" && (arrays.size != 1 || labels.size() > 8 || arrays.single().any { !it.isJsonNull && it.asDouble < 0 })) return false
        return arrays.all { values -> values.size() == labels.size() && values.all {
            it.isJsonNull || it.isJsonPrimitive && it.asJsonPrimitive.isNumber && it.asDouble.let { n ->
                n.isFinite() && (n == 0.0 || kotlin.math.abs(n) in 1e-100..1e100)
            }
        } }
    }
}
