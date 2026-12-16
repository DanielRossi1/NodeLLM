package nodellm.gateway

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO

private fun png(width: Int, height: Int): ByteArray = ByteArrayOutputStream().also {
    ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", it)
}.toByteArray()

private fun jpegWithOrientation(value: Int): ByteArray {
    val plain = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(8, 4, BufferedImage.TYPE_INT_RGB), "jpg", it) }.toByteArray()
    val tiff = byteArrayOf(0x4D, 0x4D, 0, 0x2A, 0, 0, 0, 8, 0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, value.toByte(), 0, 0, 0, 0, 0, 0)
    val body = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII) + tiff
    val app1 = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), ((body.size + 2) shr 8).toByte(), (body.size + 2).toByte()) + body
    return plain.copyOf(2) + app1 + plain.copyOfRange(2, plain.size)
}

/** Header-only limits, EXIF orientation, truncation and the PREPARING to READY or FAILED path for images. */
fun main() {
    val root = File(System.getProperty("java.io.tmpdir"), "image-checks").apply { deleteRecursively(); mkdirs() }
    fun file(name: String, bytes: ByteArray) = root.resolve(name).apply { writeBytes(bytes) }
    val good = png(40, 20)
    check(ImageHeader.size(file("a.png", good)) == ImageHeader.Size(40, 20) && ImageHeader.complete(root.resolve("a.png")))
    val cut = file("cut.png", good.copyOf(good.size - 12))
    check(ImageHeader.size(cut) != null && !ImageHeader.complete(cut)) { "A truncated PNG keeps its header but is incomplete" }
    val huge = good.copyOf().also { it[16] = 0; it[17] = 0; it[18] = 0xEA.toByte(); it[19] = 0x60; it[20] = 0; it[21] = 0; it[22] = 0xEA.toByte(); it[23] = 0x60 }
    val limits = ImageLimits()
    val declared = ImageHeader.size(file("huge.png", huge))!!
    check(declared == ImageHeader.Size(60000, 60000) && ImageHeader.complete(root.resolve("huge.png")))
    check(ImageGeometry.reject(declared.width, declared.height, 90, limits)?.contains("16384") == true) { "Declared 3.6 Gpixel is rejected from the header" }
    check(ImageGeometry.reject(8000, 6000, 90, limits)?.contains("megapixels") == true)
    check(ImageGeometry.reject(8000, 5000, 90, limits) == null && ImageGeometry.reject(10, 10, 13L shl 20, limits)?.contains("MiB") == true)
    check(ImageGeometry.reject(0, 5, 10, limits) != null)
    val jpeg = file("o.jpg", jpegWithOrientation(6))
    check(ImageHeader.size(jpeg) == ImageHeader.Size(8, 4) && ImageHeader.complete(jpeg) && ImageExif.orientation(jpeg) == 6)
    check(ImageExif.orientation(file("plain.jpg", ByteArrayOutputStream().also { ImageIO.write(BufferedImage(8, 4, 1), "jpg", it) }.toByteArray())) == 1)
    check(ImageExif.orientation(file("bad.jpg", jpegWithOrientation(9))) == 1)
    check(!ImageHeader.complete(file("cut.jpg", jpegWithOrientation(3).let { it.copyOf(it.size - 10) })))
    check(ImageGeometry.oriented(8, 4, 6) == (4 to 8) && ImageGeometry.oriented(8, 4, 3) == (8 to 4))
    check(ImageGeometry.fit(4000, 3000, 1024) == (1024 to 768) && ImageGeometry.fit(30, 20, 1024) == (30 to 20) && ImageGeometry.fit(1, 5000, 1024) == (1 to 1024))
    check(ImageGeometry.sampleSize(4000, 3000, 1024) == 2 && ImageGeometry.sampleSize(1500, 900, 1024) == 1)
    check(ImageHeader.size(file("txt.png", "not an image at all, plain text".toByteArray())) == null)
    check(ImageHeader.size(file("empty", ByteArray(0))) == null && !ImageHeader.complete(root.resolve("empty")))
    val webp = ByteArray(30).also {
        "RIFF".toByteArray().copyInto(it); it[4] = 22; "WEBPVP8X".toByteArray().copyInto(it, 8); it[24] = 0x63; it[27] = 0x31; it[28] = 0x01
    }
    check(ImageHeader.size(file("x.webp", webp)) == ImageHeader.Size(100, 306) && ImageHeader.complete(root.resolve("x.webp")))
    val highBitRiff = webp.copyOf().also { it[4] = 0; it[5] = 0; it[6] = 0; it[7] = 0x80.toByte() }
    check(!ImageHeader.complete(file("riff-high-bit.webp", highBitRiff))) { "A RIFF size with the high bit set is far past a 30-byte file" }
    lifecycle(root.resolve("store"), good)
    println("Image checks passed: header limits, EXIF, truncation, geometry, READY/FAILED lifecycle")
}

private fun lifecycle(storeRoot: File, source: ByteArray) {
    val store = AttachmentStore(storeRoot)
    val ok = object : AttachmentPreparer by TextOnlyPreparer {
        override fun image(file: File, output: File, limits: ImageLimits): PreparedImage {
            val size = ImageHeader.size(file)?.takeIf { ImageHeader.complete(file) } ?: throw DocumentRejected("The image file is truncated or damaged.")
            output.writeBytes(file.readBytes()); return PreparedImage(size.width, size.height, size.width, size.height, 1)
        }
    }
    fun upload(service: Attachments, user: String, bytes: ByteArray): AttachmentMeta {
        val meta = store.create(user, "x.png", bytes.size.toLong(), null)
        store.append(user, meta.id, 0, bytes)
        return service.complete(user, meta.id).let { store.get(user, meta.id)!! }
    }
    val service = Attachments(store, ok, executor = { it.run() })
    val ready = upload(service, "u1", source)
    check(ready.state == "READY" && ready.width == 40 && ready.height == 20 && store.preparedImage("u1", ready.id).isFile) { ready }
    check(store.preparedImagePartial("u1", ready.id).exists().not())
    val view = service.view(ready)
    check(view["usable"] == false && view["reason"] == "The active model does not accept images.") { "Vision off: READY but unusable: $view" }
    check(upload(service, "u1", source.copyOf(source.size - 12)).state == "FAILED")
    val failed = upload(Attachments(store, TextOnlyPreparer, executor = { it.run() }), "u1", source)
    check(failed.state == "FAILED" && failed.reason!!.contains("unavailable") && !store.preparedImage("u1", failed.id).exists())
    check(store.get("u2", ready.id) == null) { "Another user cannot resolve the image" }
    check(store.delete("u1", ready.id) && !store.preparedImage("u1", ready.id).exists())
}
