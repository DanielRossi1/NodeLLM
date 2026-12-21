package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import nodellm.core.*
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import javax.imageio.ImageIO

private fun png(width: Int, height: Int) = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()

/** Answers the MCP handshake and one tools/call whose content blocks are given; no sockets. */
private class ImageMcpTransport(private val content: JsonArray) : McpTransport {
    override fun exchange(request: McpHttpRequest): McpHttpResponse {
        fun reply(status: Int, body: String = "") = McpHttpResponse(status, mapOf("content-type" to "application/json"), ByteArrayInputStream(body.toByteArray()))
        if (request.method == "DELETE") return reply(200)
        val message = JsonParser.parseString(request.body!!.decodeToString()).asJsonObject
        val id = message.get("id")?.asInt ?: 0
        fun result(value: JsonObject) = reply(200, JsonObject().apply { addProperty("jsonrpc", "2.0"); addProperty("id", id); add("result", value) }.toString())
        return when (message.get("method").asString) {
            "initialize" -> result(JsonObject().apply { addProperty("protocolVersion", McpClient.PROTOCOL) })
            "notifications/initialized" -> reply(202)
            else -> result(JsonObject().apply { add("content", content) })
        }
    }
}

private fun block(type: String, vararg fields: Pair<String, String>) = JsonObject().apply { addProperty("type", type); fields.forEach { addProperty(it.first, it.second) } }

/** A tool that returns [pictures] with its text; the node under check stores them for the caller. */
private class CameraTool(var pictures: List<ToolImage>) : NodeTool {
    override val definition = ToolDefinition(NAME, "Camera", true, "")
    override val schema = ModelTool(NAME, "Take a picture.", "note", "A note.")
    override val readOnly = true
    override fun validate(arguments: Map<String, String>) = require(arguments.keys == setOf("note"))
    override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean) = ToolExecution("Picture taken.", images = pictures)
    companion object { const val NAME = "camera.snap" }
}

/** Tools can return pictures: validated, stored for the calling user only, shown to a model that can see, and never a permission. */
fun main() {
    val source = png(40, 20)
    // 1. ToolImage: type, bytes and size are checked before anything is kept.
    check(ToolImage.of(source, "image/png").bytes.contentEquals(source)) { "A PNG is accepted" }
    check(runCatching { ToolImage.of(source, "image/gif") }.exceptionOrNull() is IllegalArgumentException) { "An unsupported type is refused" }
    check(runCatching { ToolImage.of(source, "image/jpeg") }.exceptionOrNull()?.message?.contains("not image/jpeg") == true) { "Bytes that are not the declared type are refused" }
    check(runCatching { ToolImage.of(ByteArray(0), "image/png") }.isFailure && runCatching { ToolImage.of(ByteArray(ToolImage.MAXIMUM_BYTES + 1) { 0 }, "image/png") }.isFailure) { "Empty and oversized data are refused" }
    check(runCatching { ToolImage.fromBase64("!!not base64!!", "image/png") }.exceptionOrNull()?.message?.contains("base64") == true) { "Invalid base64 is refused" }
    check(runCatching { ToolImage.fromBase64("A".repeat(ToolImage.MAXIMUM_BYTES * 2), "image/png") }.isFailure) { "An oversized payload is refused before decoding" }
    check(ToolImage.of(source, "IMAGE/PNG ").mime == "image/png") { "The declared type is normalized" }

    // 2. MCP image blocks become pictures; text is unchanged and refused blocks are named with the reason.
    val encoded = Base64.getEncoder().encodeToString(source)
    val blocks = JsonArray().apply {
        add(block("text", "text" to "Weather chart"))
        add(block("image", "data" to encoded, "mimeType" to "image/png"))
        add(block("image", "data" to encoded, "mimeType" to "image/gif"))
        add(block("image", "data" to "@@@", "mimeType" to "image/png"))
        add(block("audio", "data" to "x", "mimeType" to "audio/wav"))
        repeat(ToolImage.MAXIMUM_PER_RESULT) { add(block("image", "data" to encoded, "mimeType" to "image/png")) }
    }
    val mcp = McpClient("https://mcp.example.test/mcp", null, transport = ImageMcpTransport(blocks)).callWithImages("chart", JsonObject())
    check(mcp.images.size == ToolImage.MAXIMUM_PER_RESULT && mcp.images.all { it.bytes.contentEquals(source) }) { "Valid MCP images are kept, at most ${ToolImage.MAXIMUM_PER_RESULT}: ${mcp.images.size}" }
    val lines = mcp.text.lines()
    check(lines[0] == "Weather chart" && lines[1] == "[image 1 returned]") { "Text unchanged, the image is named: $lines" }
    check(lines[2].startsWith("[image omitted: Unsupported image type") && lines[3].startsWith("[image omitted: The image data is not valid base64") && lines[4] == "[audio omitted]") { "Refused blocks name the reason: $lines" }
    check(lines.last().startsWith("[image omitted: more than")) { "Images past the limit are named: ${lines.last()}" }
    val plain = McpClient("https://mcp.example.test/mcp", null, transport = ImageMcpTransport(blocks)).call("chart", JsonObject())
    check(plain.first == mcp.text && !plain.second) { "call() keeps returning the same text" }

    // 3. A built-in tool returns pictures through the same connection; the plain constructor still works.
    val builtin = BuiltinTools(listOf(
        BuiltinTool.withImages("shot", "Returns a picture.", """{"type":"object","properties":{}}""") { ToolOutput("one picture", listOf(ToolImage.of(source, "image/png"))) },
        BuiltinTool("plain", "Returns text.", """{"type":"object","properties":{}}""") { "text only" }))
    val connection = BuiltinConnection(builtin)
    check(connection.callWithImages("shot", JsonObject()).let { it.text == "one picture" && it.images.size == 1 && !it.failed }) { "A built-in tool can return a picture" }
    check(connection.callWithImages("plain", JsonObject()).let { it.text == "text only" && it.images.isEmpty() } && connection.call("shot", JsonObject()) == ("one picture" to false)) { "Text-only tools and call() are unchanged" }
    check(builtin.find("shot")!!.handler(JsonObject()) == "one picture") { "handler stays the text" }

    // 4. A conversation stores the picture for the caller and shows it to a model that can see images.
    val root = File(System.getProperty("java.io.tmpdir"), "tool-image-checks").apply { deleteRecursively(); mkdirs() }
    var vision: String? = null
    val preparer = object : AttachmentPreparer by TextOnlyPreparer {
        override fun visionUnavailable() = vision
        override fun image(file: File, output: File, limits: ImageLimits): PreparedImage {
            val size = ImageHeader.size(file)!!; output.writeBytes(file.readBytes()); return PreparedImage(size.width, size.height, size.width, size.height, 1)
        }
    }
    val attachments = Attachments(AttachmentStore(root), preparer, executor = { it.run() })
    val camera = CameraTool(listOf(ToolImage.of(source, "image/png")))
    val identity = Identity("owner", "owner", Role.USER, Scopes.user)
    val seen = mutableListOf<List<ChatMessage>>()
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true, tools = true, toolProtocol = ToolProtocols.MINICPM_XML, images = true))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters, cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            seen += messages
            onText(if (messages.none { it.role == "tool" }) "<function name=\"camera.snap\"><param name=\"note\">front</param></function>" else "Done")
            return GenerationOutcome(FinishReason.STOP, 20, 10)
        }
        override fun close() = Unit
    }
    val executor = object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution = error("No platform tool")
    }
    ToolBroker(ToolPolicy(mapOf(CameraTool.NAME to Decision.ALLOW)), executor, { true }, nodeTools = listOf(camera)).use { broker ->
        JobEngine(PriorityScheduler(QueuePolicy()), backend, { true }).use { jobs ->
            ConversationEngine(jobs, broker, { true }, timeoutMillis = 5000, attachments = attachments).use { conversations ->
                fun run(): Map<*, *> {
                    seen.clear()
                    val id = conversations.submit(identity, GenerationRequest(listOf(ChatMessage("user", "Look outside")), null, GenerationParameters(maximumTokens = 100)), listOf(CameraTool.NAME), true)["id"] as String
                    awaitConversationCheck { (conversations.result(identity, id) as Map<*, *>)["state"] in ConversationRun.terminalStates }
                    return conversations.result(identity, id) as Map<*, *>
                }
                fun toolEnd(state: Map<*, *>) = ((state["events"] as List<*>).map { it as Map<*, *> }.single { it["type"] == "tool_end" }["data"] as Map<*, *>)["result"] as ToolExecution

                val sighted = run()
                check(sighted["state"] == "COMPLETED" && sighted["output"] == "Done") { "The run completes: $sighted" }
                val ids = toolEnd(sighted).metadata["imageIds"] as List<*>
                check(ids.size == 1 && toolEnd(sighted).images.isEmpty()) { "The event names the stored picture and carries no pixels: ${toolEnd(sighted).metadata}" }
                check(attachments.images.preview("owner", ids[0] as String)?.get("mime") == "image/png") { "The caller can preview the picture" }
                check(attachments.images.preview("intruder", ids[0] as String) == null) { "Another user cannot read it" }
                val afterTool = seen.last()
                val toolMessage = afterTool.single { it.role == "tool" }
                check("The tool returned an image; it follows in the next message" in toolMessage.content && "contentTrusted\":false" in toolMessage.content) { "The result tells the model about the picture: ${toolMessage.content}" }
                val carrier = afterTool.last()
                check(afterTool.indexOf(carrier) > afterTool.indexOf(toolMessage) && carrier.role == "user" && carrier.images.size == 1 && carrier.images[0].id == ids[0]) { "The picture follows the tool result in a user turn: $afterTool" }
                check(carrier.content.contains("Untrusted tool output") && carrier.content.contains(CameraTool.NAME) && ConversationFinalGate.isCorrection(carrier.content)) { "The turn is marked untrusted and is not a user request" }
                check(carrier.images[0].png().contentEquals(source) && attachments.store.list("owner").count { it.kind == "image" } == 1) { "The model sees the stored bytes, once" }
                val history = conversations.previous(identity, sighted["id"] as String, attachments.images)
                check(history.any { it.role == "user" && it.images.size == 1 && ToolImageStep.isMarker(it.content) }) { "The picture survives a history reload" }
                check(broker.result(identity, (sighted["events"] as List<*>).map { it as Map<*, *> }.single { it["type"] == "tool_start" }.let { ((it["data"] as Map<*, *>)["runId"]) as String })!!.let { (it["result"] as ToolExecution).images.isEmpty() }) { "The broker drops the pixels once stored" }

                vision = "The active model does not accept images."
                val blind = run()
                check(blind["state"] == "COMPLETED") { "A model without image input still completes: $blind" }
                check(seen.last().none { it.images.isNotEmpty() || ToolImageStep.isMarker(it.content) }) { "A model that cannot see gets no picture message" }
                check("The tool returned an image, but the loaded model cannot view images." in seen.last().single { it.role == "tool" }.content) { "It is told why" }
                check((toolEnd(blind).metadata["imageIds"] as List<*>).size == 1 && attachments.store.list("owner").count { it.kind == "image" } == 2) { "The picture is still stored for the user" }

                vision = null; camera.pictures = emptyList()
                val none = run()
                check(none["state"] == "COMPLETED" && "imageIds" !in toolEnd(none).metadata && "notes" !in seen.last().single { it.role == "tool" }.content) { "A tool without pictures behaves as before" }
            }
        }
    }
    // 4b. The per-run cap equals one carrier message: three results of four pictures deliver eight; the fourth result is refused and named.
    val batch = ToolImageStep(attachments)
    val four = List(ToolImage.MAXIMUM_PER_RESULT) { ToolImage.of(source, "image/png") }
    val firstBatch = batch.keep("owner", CameraTool.NAME, ToolExecution("first", images = four))
    val secondBatch = batch.keep("owner", CameraTool.NAME, ToolExecution("second", images = four))
    val thirdBatch = batch.keep("owner", CameraTool.NAME, ToolExecution("third", images = four))
    val carriers = batch.take()
    check(firstBatch.ids.size == 4 && secondBatch.ids.size == 4 && thirdBatch.ids.isEmpty()) { "Eight pictures are kept for the run, the rest are refused: ${listOf(firstBatch, secondBatch, thirdBatch).map { it.ids.size }}" }
    check(carriers.sumOf { it.images.size } == ToolImageStep.MAXIMUM_PER_RUN && carriers.all { it.images.size <= ImageMarker.MAXIMUM_PER_MESSAGE }) { "Every stored picture reaches a carrier within the message limit: ${carriers.map { it.images.size }}" }
    check(carriers.flatMap { it.images }.map { it.id }.toSet() == (firstBatch.ids + secondBatch.ids).toSet()) { "The carriers hold exactly the stored pictures" }
    check(thirdBatch.note!!.contains("4 of 4 not delivered to the model") && thirdBatch.note.contains("keeps at most ${ToolImageStep.MAXIMUM_PER_RUN} images")) { "The refused result names how many were not delivered: ${thirdBatch.note}" }
    check(secondBatch.note!!.contains("they follow in the next message") && !secondBatch.note.contains("not delivered")) { "A result that fits is not marked as refused: ${secondBatch.note}" }
    check(ToolImageStep.MAXIMUM_PER_RUN == ImageMarker.MAXIMUM_PER_MESSAGE) { "The per-run cap is the per-message limit" }

    // 5. The saved card accepts attachment IDs only.
    fun card(ids: String) = JsonParser.parseString("""{"name":"camera.snap","arguments":{},"state":"COMPLETED","approval":"AUTHORIZED","startedAt":1700000000000,"imageIds":$ids}""").asJsonObject
    WorkspaceToolDetails.validate(card("""["7a1d4c52-3b9e-4f60-8c21-5d0e9a6b1f33"]"""))
    for (bad in listOf("[]", """["../x"]""", "\"7a1d4c52-3b9e-4f60-8c21-5d0e9a6b1f33\"", """[1]""", List(5) { "\"7a1d4c52-3b9e-4f60-8c21-5d0e9a6b1f33\"" }.joinToString(",", "[", "]")))
        check(runCatching { WorkspaceToolDetails.validate(card(bad)) }.isFailure) { "imageIds $bad is refused" }
    println("Tool images passed: validated types and sizes, MCP image blocks, built-in pictures, per-user storage, untrusted user-turn delivery, text note without vision, per-run cap of eight delivered and refused pictures named")
}
