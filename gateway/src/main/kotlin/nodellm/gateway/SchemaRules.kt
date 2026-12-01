package nodellm.gateway

import com.google.gson.JsonObject

/** Rule registry for one schema: each rule is defined once, and the emitted grammar only contains registered rules. */
class SchemaRules(val defs: JsonObject) {
    private val bodies = LinkedHashMap<String, String>()
    private var nodeCount = 0
    /** `$ref` name to compiled rule; null while that definition is being compiled (a cycle). */
    val definitions = HashMap<String, String?>()

    /** Registers a rule body and returns its name. */
    fun rule(body: String): String {
        if (bodies.size >= SchemaLimits.MAX_RULES) throw SchemaError("SCHEMA_TOO_LARGE",
            "The schema needs more than ${SchemaLimits.MAX_RULES} grammar rules.")
        val name = "j-n${bodies.size}"
        bodies[name] = body
        return name
    }

    /** Counts one schema node and enforces the node and depth limits. */
    fun visit(depth: Int) {
        if (depth > SchemaLimits.MAX_DEPTH) throw SchemaError("SCHEMA_TOO_DEEP",
            "The schema is nested deeper than ${SchemaLimits.MAX_DEPTH} levels.")
        if (++nodeCount > SchemaLimits.MAX_NODES) throw SchemaError("SCHEMA_TOO_LARGE",
            "The schema has more than ${SchemaLimits.MAX_NODES} nodes.")
    }

    /** The grammar body defining `answer` as [root] followed by every registered rule. */
    fun emit(root: String): String = buildString {
        append("answer ::= ").append(root).append('\n')
        for ((name, body) in bodies) append(name).append(" ::= ").append(body).append('\n')
    }
}
