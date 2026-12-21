package nodellm.gateway

/** Regression: a full project of incompressible text exported above the import cap, so its own export could not be re-imported. */
fun main() {
    val files = (1..32).map { ArchivedFile("data/f$it.txt", String(noisyText(ProjectLimits.MAX_FILE_BYTES, it.toLong()), Charsets.ISO_8859_1)) }
    ProjectLimits.validate(files)
    check(files.sumOf { ProjectLimits.utf8Length(it.text) }.toLong() == ProjectLimits.MAX_PROJECT_BYTES.toLong()) { "fixture is a full 8 MiB project" }
    val archive = ProjectArchive.write(files)
    check(archive.size > 4_194_304) { "the fixture must exceed the old 4 MiB cap (${archive.size})" }
    check(archive.size <= ProjectLimits.MAX_ARCHIVE_BYTES) { "export ${archive.size} exceeds the import cap ${ProjectLimits.MAX_ARCHIVE_BYTES}" }
    val back = ProjectArchive.read(archive)
    check(back.size == 32 && back.sortedBy { it.path }.map { it.text } == files.sortedBy { it.path }.map { it.text }) { "round trip keeps every byte" }
    // The zip-bomb ratio guard still rejects highly compressible data under the larger cap.
    check(runCatching { ProjectArchive.read(zipOf(listOf("bomb.txt" to ByteArray(200_000) { 'a'.code.toByte() }))) }.isFailure)
    println("Project archive round-trip checks passed: a full incompressible project re-imports its own export")
}
