package nodellm.gateway

import java.io.File

/** Capture files: only our own random names resolve, empty or cancelled captures are discarded, stale ones are purged. */
fun main() {
    val root = File(System.getProperty("java.io.tmpdir"), "capture-folder-checks").apply { deleteRecursively() }
    var now = 1_000_000_000L
    val folder = CaptureFolder(File(root, "capture"), { now })
    val first = folder.create().apply { setLastModified(now) }
    check(first.isFile && first.length() == 0L && !folder.written(first)) { "A new capture file is empty until the camera writes it" }
    check(folder.resolve(first.name) == first) { "Its own name resolves" }
    first.writeBytes(byteArrayOf(1, 2, 3)); first.setLastModified(now)
    check(folder.written(first))
    for (bad in listOf("../${first.name}", "x.jpg", "${first.name}/..", "", "${first.nameWithoutExtension}.png", "/etc/passwd", null)) check(folder.resolve(bad) == null) { "Refused: $bad" }
    File(root, "outside.jpg").writeText("secret")
    check(folder.resolve("../outside.jpg") == null)
    folder.discard(File(root, "outside.jpg")); check(File(root, "outside.jpg").isFile) { "Only names made by the folder are removed" }
    now += folder.lifetimeMillis + 1
    check(folder.resolve(first.name) == null) { "An expired capture is refused" }
    val second = folder.create()
    check(!first.exists() && second.isFile) { "Creating a capture purges the stale one" }
    folder.discard(second); check(!second.exists()) { "A cancelled capture is removed at once" }
    println("Capture folder checks passed: own names only, empty detection, cancel and expiry cleanup")
}
