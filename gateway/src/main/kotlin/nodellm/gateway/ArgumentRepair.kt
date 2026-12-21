package nodellm.gateway

import nodellm.core.ToolCall
import nodellm.core.ModelTool

/**
 * Repairs a model call before the schema judges it: a synonym for the single required argument is renamed ([ArgumentSynonyms]),
 * then typed values are coerced to their canonical text ([nodellm.core.ArgumentType]). A value that cannot be read stays as written,
 * so the schema refuses it with the normal correction. Values are never written to diagnostics, only field names.
 */
internal object ArgumentRepair {
    fun repair(schemas: List<ModelTool>, call: ToolCall): ToolCall {
        val schema = schemas.firstOrNull { it.name == call.name } ?: return call
        val healed = ArgumentSynonyms.heal(schema, call.arguments)
        val renamed = healed?.arguments ?: call.arguments
        healed?.let { ToolCallDiagnostics.healed(call.name, it.from, it.to) }
        val coerced = renamed.mapValues { (key, value) -> schema.typeOf(key).coerce(value) ?: value }
        val repaired = if (call.name == UserQuestion.NAME) UserQuestion.withThreeChoices(coerced) else coerced
        return if (repaired == call.arguments) call else call.copy(arguments = repaired)
    }
}
