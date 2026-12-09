package nodellm.gateway

import nodellm.core.ChatMessage
import nodellm.core.GenerationParameters
import nodellm.core.ImageMarker
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO

private fun png(width: Int, height: Int) = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()

/** READY images become typed inputs of their own user turn, by ID and owner only; unavailable vision keeps them out. */
fun main() {
    val root = File(System.getProperty("java.io.tmpdir"), "image-expand-checks").apply { deleteRecursively(); mkdirs() }
    val store = AttachmentStore(root)
    var vision: String? = "The active model does not accept images."
    val preparer = object : AttachmentPreparer by TextOnlyPreparer {
        override fun visionUnavailable() = vision
        override fun image(file: File, output: File, limits: ImageLimits): PreparedImage {
            val size = ImageHeader.size(file)!!; output.writeBytes(file.readBytes()); return PreparedImage(size.width, size.height, size.width, size.height, 1)
        }
    }
    val service = Attachments(store, preparer, executor = { it.run() })
    fun upload(user: String, name: String, bytes: ByteArray): String {
        val meta = store.create(user, name, bytes.size.toLong(), null); store.append(user, meta.id, 0, bytes); service.complete(user, meta.id); return meta.id
    }
    val source = png(40, 20)
    val image = upload("owner", "a.png", source); val note = upload("owner", "n.txt", "Revenue 42".toByteArray())
    fun request(vararg ids: String) = GenerationRequest(listOf(ChatMessage("user", "What is this?")), null, GenerationParameters(), attachments = mapOf(0 to ids.toList()))
    check(service.imageInputReason() == "The active model does not accept images.") { "The published capability carries the reason while vision is off" }
    val refused = runCatching { service.expand("owner", request(image), 1000) }.exceptionOrNull()
    check(refused is IllegalArgumentException && refused.message!!.contains("does not accept images")) { "Vision off keeps the image out: $refused" }
    vision = null
    check(service.imageInputReason() == null) { "The published capability is on only when the runtime accepts images" }
    val expanded = service.expand("owner", request(image, note), 1000)
    val message = expanded.messages.single()
    check(message.images.size == 1 && message.images[0].id == image && message.images[0].width == 40 && message.images[0].height == 20) { message.images }
    check(message.images[0].png().contentEquals(source)) { "The image is the owner's prepared file" }
    check(message.content.contains("Revenue 42") && message.content.endsWith("What is this?") && expanded.attachments.isEmpty()) { "Documents are still inlined as text" }
    check(service.expand("owner", request(image), 1000).messages.single().content == "What is this?") { "An image adds no text to its turn" }
    check(runCatching { service.expand("intruder", request(image), 1000) }.exceptionOrNull() is IllegalArgumentException) { "Another user cannot attach the image" }
    check(runCatching { ChatMessage("assistant", "x", images = message.images) }.isFailure) { "Images belong to user turns" }
    check(message.copy(content = "shorter").images == message.images) { "A copied turn keeps its images" }
    check(ImageMarker.strip("a${ImageMarker.CHARACTER}b") == "ab" && ImageMarker.prefix(2) == "${ImageMarker.CHARACTER}${ImageMarker.CHARACTER}")
    println("Image expand checks passed: IDs only, owner isolation, availability gate, marker handling")
}
