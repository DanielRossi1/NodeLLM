package nodellm.gateway

import java.nio.charset.StandardCharsets

/** Hostile and oversized archives: each must fail before any project is created. */
fun main() {
    fun rejected(bytes: ByteArray): Throwable? = runCatching { ProjectArchive.read(bytes) }.exceptionOrNull()
    fun text(value: String) = value.toByteArray(Charsets.UTF_8)
    fun expectInvalid(label: String, bytes: ByteArray) {
        val error = rejected(bytes)
        check(error is IllegalArgumentException && error !is ProjectLimit) { "$label: expected IllegalArgumentException, got $error" }
    }
    fun expectLimit(label: String, bytes: ByteArray) = check(rejected(bytes) is ProjectLimit) { "$label: expected ProjectLimit, got ${rejected(bytes)}" }

    // Zip-slip and unsafe paths: every form must fail through the shared project path rule.
    for (name in listOf("../escape.txt", "/absolute.txt", "a/../b.txt", "a/./b.txt", "C:windows.txt", "back\\slash.txt", "a//b.txt")) expectInvalid("path $name", zipOf(listOf(name to text("x"))))
    // Symbolic links and devices are refused from the Unix mode; regular Unix files stay allowed.
    val link = patchEntry(zipOf(listOf("link.txt" to text("target.txt"))), "link.txt", madeBy = 0x031E, attributes = 0xA1FFL shl 16)
    expectInvalid("symlink", link)
    val device = patchEntry(zipOf(listOf("dev.txt" to text("x"))), "dev.txt", madeBy = 0x031E, attributes = 0x21B6L shl 16)
    expectInvalid("device", device)
    val regular = patchEntry(zipOf(listOf("plain.txt" to text("ok"))), "plain.txt", madeBy = 0x031E, attributes = 0x81A4L shl 16)
    check(ProjectArchive.read(regular).single().text == "ok") { "A regular Unix file must be accepted" }
    // Non-UTF-8 names and text, NUL bytes, duplicate names.
    expectInvalid("latin1 name", zipOf(listOf("café.txt" to text("x")), StandardCharsets.ISO_8859_1))
    expectInvalid("latin1 text", "ÿþ".toByteArray(StandardCharsets.ISO_8859_1).let { zipOf(listOf("t.txt" to it)) })
    expectInvalid("NUL text", zipOf(listOf("t.txt" to text("a\u0000b"))))
    expectInvalid("duplicate names", zipWithDuplicateName("a.txt", text("1"), text("2")))
    expectInvalid("file under folder name", zipOf(listOf("a" to text("1"), "a/b.txt" to text("2"))))
    expectInvalid("not a zip", text("hello"))
    expectInvalid("truncated zip", zipOf(listOf("a.txt" to text("hello"))).copyOf(20))
    // Compression bomb: 32 KiB of one byte deflates far beyond 100:1.
    val bomb = zipOf(listOf("bomb.txt" to ByteArray(32_000) { 'a'.code.toByte() }))
    check(rejected(bomb)?.message?.contains("bomb") == true) { "A bomb must be refused as a bomb: ${rejected(bomb)}" }
    // A declared size that disagrees with the data is refused.
    val lying = patchEntry(zipOf(listOf("t.txt" to text("hello world ".repeat(10)))), "t.txt", size = 5)
    expectInvalid("declared size", lying)
    // Quotas: the shared project rule (file size, project total, file count) and the archive-level size and entry count.
    fun file(name: String, size: Int, seed: Long) = ArchivedFile(name, String(CharArray(size) { 'a' + ((it * 31 + seed.toInt()) % 26) }))
    expectLimit("oversized file", zipOf(listOf("big.txt" to noisyText(ProjectLimits.MAX_FILE_BYTES + 1, 1))))
    check(runCatching { ProjectLimits.validate(listOf(file("big.txt", ProjectLimits.MAX_FILE_BYTES + 1, 1))) }.exceptionOrNull() is ProjectLimit) { "file size rule" }
    check(runCatching { ProjectLimits.validate((1..32).map { file("f$it.txt", ProjectLimits.MAX_FILE_BYTES, it.toLong()) }) }.isSuccess) { "8 MiB exactly fits" }
    check(runCatching { ProjectLimits.validate((1..33).map { file("f$it.txt", ProjectLimits.MAX_FILE_BYTES, it.toLong()) }) }.exceptionOrNull() is ProjectLimit) { "project total rule" }
    check(runCatching { ProjectLimits.validate((1..500).map { ArchivedFile("f$it.txt", "x") }) }.isSuccess) { "500 files fit" }
    check(runCatching { ProjectLimits.validate((1..501).map { ArchivedFile("f$it.txt", "x") }) }.exceptionOrNull() is ProjectLimit) { "file count rule" }
    check(ProjectArchive.read(zipOf((1..500).map { "f$it.txt" to text("x") })).size == 500) { "500 small files read from an archive" }
    expectLimit("entry count", zipOf((1..601).map { "d$it/" to ByteArray(0) }))
    expectLimit("archive size", ByteArray(ProjectLimits.MAX_ARCHIVE_BYTES + 1))
    check(ProjectLimits.utf8Length("é€🚀") == text("é€🚀").size && ProjectLimits.utf8Length("\uD800") == 1 && ProjectLimits.utf8Length("") == 0) { "utf8Length matches the encoder" }
    // Folder entries are accepted when empty and never become files.
    val folders = ProjectArchive.read(zipOf(listOf("src/" to ByteArray(0), "src/main.py" to text("print(1)"))))
    check(folders.map { it.path } == listOf("src/main.py")) { "Folder entries must not become files" }
    println("Project archive rejection checks passed: unsafe paths, links, encodings, NUL, duplicates, bombs, declared sizes and quotas")
}
