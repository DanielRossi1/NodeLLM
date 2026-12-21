package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO

private fun jpeg(width: Int, height: Int): ByteArray =
    ByteArrayOutputStream().also { ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "jpg", it) }.toByteArray()

/** An external MCP server whose tool answers with one picture; reads and listings are plain text. */
private class PictureServer(private val picture: ToolImage) : McpConnection {
    override fun tools() = listOf(McpClient.Tool("snap", "Take a picture", null))
    override fun call(name: String, arguments: JsonObject): Pair<String, Boolean> = error("the image path must use callWithImages")
    override fun callWithImages(name: String, arguments: JsonObject) = McpToolResult("external photo", false, listOf(picture))
    override fun resources() = listOf(McpClient.Resource("https://mcp.example.test/note", "note", "A note", "text/plain"))
    override fun readResource(uri: String) = "note text"
}

/**
 * Pictures a tool returns reach the model through mcp.call, the only path the model has to MCP tools: an external server's picture,
 * the built-in camera (off, then on), a resource read that carries none, and a conversation that keeps and delivers the picture.
 */
fun main() {
    val source = jpeg(64, 48)
    val photo = ToolImage.of(source, "image/jpeg")
    val user = Identity("user-1", "client-1", Role.USER, Scopes.user)
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val services = FakeServices(camera = FakeCamera(CapturedPhoto(source, 64, 48)), permissions = FakePermissions(BuiltinService.CAMERA))
    val servers = McpServers(null, McpMemoryVault(), clock = { 0L }, builtin = services.tools { 0L }) { _, _, _ -> PictureServer(photo) }
    fun mcpCall(server: String, tool: String, arguments: String = "{}") =
        McpCallTool(servers).execute(user, mapOf("server" to server, "tool" to tool, "arguments" to arguments)) { false }

    // 1. The built-in camera is off by default: the call says so and carries no picture.
    val offCamera = mcpCall("builtin", "camera_capture")
    check(offCamera.failed && offCamera.images.isEmpty() && offCamera.output.contains(BuiltinService.CAMERA.offText)) { "An off camera answers with its off text: ${offCamera.output}" }
    check(services.camera.facings.isEmpty()) { "An off camera never takes a photo" }

    // 2. Switched on with the permission, the camera's JPEG reaches the ToolExecution through mcp.call.
    check(servers.setBuiltinService(BuiltinService.CAMERA, true) == SwitchChange.CHANGED) { "The camera switch turns on with its permission" }
    val camera = mcpCall("builtin", "camera_capture", """{"facing":"front"}""")
    check(!camera.failed && camera.images.size == 1 && camera.images[0].mime == "image/jpeg" && camera.images[0].bytes.contentEquals(source)) {
        "The built-in camera picture is in the ToolExecution: ${camera.images.size} ${camera.output}"
    }
    check(services.camera.facings == listOf(Facing.FRONT) && camera.metadata["contentTrusted"] == false) { "The camera takes the front photo and the result stays untrusted" }

    // 3. An external MCP server's picture reaches the ToolExecution through mcp.call as well.
    val added = servers.add("Photo Server", "https://mcp.example.test/mcp", null)
    servers.update(added.id, enabled = true, disabledTools = null, token = null)
    val external = mcpCall("Photo Server", "snap")
    check(!external.failed && external.output.contains("external photo") && external.images.size == 1 && external.images[0].bytes.contentEquals(source)) {
        "An external picture is in the ToolExecution: ${external.images.size} ${external.output}"
    }
    check(external.metadata["contentTrusted"] == false) { "An external result stays untrusted" }

    // 4. A resource read is text only: it carries no picture and keeps the read path.
    val read = mcpCall("Photo Server", McpReads.RESOURCE, """{"uri":"https://mcp.example.test/note"}""")
    check(!read.failed && read.output.contains("note text") && read.images.isEmpty()) { "A resource read carries no picture: ${read.output}" }

    // 5. The plain call() keeps returning text and failure only, unchanged for callers that show no pictures.
    check(servers.call("Photo Server", "snap", JsonObject()) == ("external photo" to false)) { "call() returns the text of callWithImages" }

    // 6. A conversation keeps the picture for its owner and delivers it to a model that can see images.
    val root = File(System.getProperty("java.io.tmpdir"), "mcp-image-checks").apply { deleteRecursively(); mkdirs() }
    val preparer = object : AttachmentPreparer by TextOnlyPreparer {
        override fun visionUnavailable(): String? = null
        override fun image(file: File, output: File, limits: ImageLimits): PreparedImage {
            val size = ImageHeader.size(file)!!; output.writeBytes(file.readBytes()); return PreparedImage(size.width, size.height, size.width, size.height, 1)
        }
    }
    val attachments = Attachments(AttachmentStore(root), preparer, executor = { it.run() })
    val seen = mutableListOf<List<ChatMessage>>()
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true, tools = true, toolProtocol = ToolProtocols.MINICPM_XML, images = true))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters, cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            seen += messages
            onText(if (messages.none { it.role == "tool" }) "<function name=\"mcp.call\"><param name=\"server\">builtin</param><param name=\"tool\">camera_capture</param><param name=\"arguments\">{}</param></function>" else "Done")
            return GenerationOutcome(FinishReason.STOP, 20, 10)
        }
        override fun close() = Unit
    }
    val executor = object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution = error("No platform tool")
    }
    ToolBroker(ToolPolicy(mapOf(McpCallTool.NAME to Decision.ALLOW)), executor, { true }, nodeTools = listOf(McpCallTool(servers))).use { broker ->
        JobEngine(PriorityScheduler(QueuePolicy()), backend, { true }).use { jobs ->
            ConversationEngine(jobs, broker, { true }, timeoutMillis = 5000, attachments = attachments).use { conversations ->
                val id = conversations.submit(user, GenerationRequest(listOf(ChatMessage("user", "Look outside")), null, GenerationParameters(maximumTokens = 100)),
                    listOf(McpCallTool.NAME), true)["id"] as String
                // The camera asks the master for each call: the master approves whatever waits, as the phone would.
                val deadline = System.nanoTime() + 10_000_000_000L
                var state: Map<*, *>
                while (true) {
                    broker.pending(master, Channel.NATIVE).forEach { broker.approve(master, Channel.NATIVE, it["id"] as String, true) }
                    state = conversations.result(user, id) as Map<*, *>
                    if (state["state"] in ConversationRun.terminalStates || System.nanoTime() > deadline) break
                    Thread.sleep(5)
                }
                check(state["state"] == "COMPLETED" && state["output"] == "Done") { "The run completes: $state" }
                val end = ((state["events"] as List<*>).map { it as Map<*, *> }.single { it["type"] == "tool_end" }["data"] as Map<*, *>)["result"] as ToolExecution
                val ids = end.metadata["imageIds"] as List<*>
                check(ids.size == 1 && end.images.isEmpty()) { "The mcp.call result names the stored picture and carries no pixels: ${end.metadata}" }
                check(attachments.images.preview("user-1", ids[0] as String)?.get("mime") == "image/png") { "The owner can preview the stored picture (served as PNG)" }
                check(attachments.images.preview("intruder", ids[0] as String) == null) { "Another user cannot read it" }
                val afterTool = seen.last()
                val toolMessage = afterTool.single { it.role == "tool" }
                check("The tool returned an image; it follows in the next message" in toolMessage.content) { "The tool result tells the model about the picture: ${toolMessage.content}" }
                val carrier = afterTool.last()
                check(carrier.role == "user" && carrier.images.size == 1 && carrier.images[0].id == ids[0] && ConversationFinalGate.isCorrection(carrier.content)) {
                    "The picture follows the tool result as untrusted user-turn data: $afterTool"
                }
                check(carrier.content.contains(McpCallTool.NAME) && attachments.store.list("user-1").count { it.kind == "image" } == 1) { "The picture is stored once for the owner" }
            }
        }
    }
    println("MCP image checks passed: mcp.call returns built-in camera and external server pictures, resource reads stay text, call() unchanged, conversation stores and delivers the picture to the owner")
}
