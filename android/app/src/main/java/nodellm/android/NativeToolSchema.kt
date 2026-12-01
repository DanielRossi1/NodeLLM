package nodellm.android

import nodellm.core.ModelTool

object NativeToolSchema {
    fun json(tools: List<ModelTool>): ByteArray = nodellm.gateway.ModelJson.write(tools.map { tool ->
        mapOf("type" to "function", "function" to mapOf("name" to tool.name, "description" to tool.description,
            "parameters" to mapOf("type" to "object", "properties" to tool.arguments.associate { (name, description) ->
                name to mapOf("type" to "string", "description" to description) },
                "required" to tool.arguments.map { it.first }.filterNot { it in tool.optional }, "additionalProperties" to false)))
    }).toByteArray()
}
