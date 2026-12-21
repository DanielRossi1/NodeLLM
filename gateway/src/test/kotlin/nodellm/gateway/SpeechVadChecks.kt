package nodellm.gateway

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

private fun pinText(file: String, size: Int, sha: String) = "# comment\nfile=$file\nsize=$size\nsha256=$sha\n"

private fun pinParsing() {
    val bytes = "model".toByteArray()
    val sha = sha256Hex(bytes)
    val pin = SpeechVadPin.parse(pinText("ggml-silero.bin", bytes.size, sha))
    check(pin == SpeechVadPin("ggml-silero.bin", bytes.size.toLong(), sha)) { "a well-formed pin parses" }
    check(SpeechVadPin.parse(pinText("../escape.bin", bytes.size, sha)) == null) { "a path in the file name is refused" }
    check(SpeechVadPin.parse(pinText("ok.bin", bytes.size, sha.uppercase())) == null) { "the SHA-256 must be lowercase hex" }
    check(SpeechVadPin.parse(pinText("ok.bin", 0, sha)) == null && SpeechVadPin.parse("file=ok.bin\nsha256=$sha") == null) { "size is required and positive" }
    check(SpeechVadPin.parse("") == null) { "an empty pin is refused" }
}

/** In-memory storage: locations are plain names, staged files are named "<location>.part<n>". */
private class MemoryVadStorage(private val failStage: Boolean = false) : SpeechVadStorage {
    val files = mutableMapOf<String, ByteArray>()
    var stagedCount = 0
    override fun locate(fileName: String): String = "/private/vad/$fileName"
    override fun size(location: String): Long? = files[location]?.size?.toLong()
    override fun open(location: String): InputStream = ByteArrayInputStream(files[location] ?: throw IOException("no file at $location"))
    override fun stage(location: String, content: InputStream): String {
        if (failStage) throw IOException("disk full")
        val staged = "$location.part${stagedCount++}"
        files[staged] = content.readBytes()
        return staged
    }
    override fun promote(staged: String, location: String) { files[location] = files.remove(staged) ?: throw IOException("nothing staged") }
    override fun discard(location: String) { files.remove(location) }
    fun partFiles(): List<String> = files.keys.filter { ".part" in it }
}

private fun installOnce() {
    val storage = MemoryVadStorage()
    val bytes = ByteArray(4096) { (it * 31).toByte() }
    val pin = SpeechVadPin("ggml-silero.bin", bytes.size.toLong(), sha256Hex(bytes))
    var packagedCalls = 0
    val first = SpeechVadInstall.install(pin, storage) { packagedCalls++; ByteArrayInputStream(bytes) }
    val target = storage.locate(pin.file)
    check(first == SpeechVadState.Ready(target) && storage.files[target]!!.contentEquals(bytes)) { "the packaged model is copied and checked: $first" }
    check(storage.partFiles().isEmpty()) { "no temporary file is left behind" }
    val again = SpeechVadInstall.install(pin, storage) { packagedCalls++; ByteArrayInputStream(bytes) }
    check(again == first && packagedCalls == 1) { "a verified copy is kept and not copied again" }

    val wrong = SpeechVadPin("ggml-corrupt.bin", bytes.size.toLong(), sha256Hex(ByteArray(bytes.size)))
    val rejected = SpeechVadInstall.install(wrong, storage) { ByteArrayInputStream(bytes) }
    check(rejected == SpeechVadState.Missing(SpeechVadInstall.FAILED_CHECK) && storage.locate(wrong.file) !in storage.files) { "a copy that fails the pin is never installed: $rejected" }
    check(storage.partFiles().isEmpty()) { "a rejected copy leaves no temporary file" }

    val failing = SpeechVadInstall.install(SpeechVadPin("ggml-disk.bin", bytes.size.toLong(), sha256Hex(bytes)), MemoryVadStorage(failStage = true)) { ByteArrayInputStream(bytes) }
    check(failing == SpeechVadState.Missing(SpeechVadInstall.NOT_INSTALLED)) { "a failed write is reported, not thrown: $failing" }

    val absent = SpeechVadInstall.install(SpeechVadPin("ggml-absent.bin", 1, sha256Hex(bytes)), storage) { null }
    check(absent == SpeechVadState.Missing(SpeechVadInstall.NOT_PACKAGED)) { "a missing asset is reported, not thrown" }
    val unreadable = SpeechVadInstall.install(SpeechVadPin("ggml-io.bin", 1, sha256Hex(bytes)), storage) { throw IOException("no asset") }
    check(unreadable == SpeechVadState.Missing(SpeechVadInstall.NOT_PACKAGED)) { "an unreadable asset counts as missing" }
    check(SpeechVadInstall.install(pin, storage) { null } == first) { "an installed model survives a missing asset" }
}

private class FixedVad(private val state: SpeechVadState) : SpeechVadSource {
    override fun probe(): SpeechVadState = state
    override fun resolve(): SpeechVadState = state
}

private fun fallbackAndStatus() {
    check(speechDecodingFor(FixedVad(SpeechVadState.Ready("/private/vad/ggml-silero.bin"))).vadModelPath == "/private/vad/ggml-silero.bin") { "a ready model enables VAD with its path" }
    check(speechDecodingFor(FixedVad(SpeechVadState.Missing(SpeechVadInstall.NOT_PACKAGED))).vadModelPath == null) { "a missing model turns VAD off, the engine still loads" }
    ConversationFixture().use { f ->
        val on = SpeechService(f.jobs, fakeHolder(FakeSpeech()), FixedVad(SpeechVadState.Ready("/private/vad/ggml-silero.bin")))
        check(on.status()["vad"] == "on" && on.status().values.none { it.toString().contains("/private") }) { "status shows on and never the path" }
        val off = SpeechService(f.jobs, fakeHolder(FakeSpeech()), FixedVad(SpeechVadState.Missing(SpeechVadInstall.NOT_PACKAGED)))
        check(off.status()["vad"] == "off" && off.status()["available"] == true && "vadReason" !in off.status()) { "off keeps speech available and hides the reason from clients" }
        check(off.status(detail = true)["vadReason"] == SpeechVadInstall.NOT_PACKAGED) { "the master sees why VAD is off" }
        check(SpeechService(f.jobs, fakeHolder(FakeSpeech())).status()["vad"] == "off") { "no source means VAD is off" }
    }
}

fun main() {
    pinParsing()
    installOnce()
    fallbackAndStatus()
    println("Speech VAD passed: pin parsing, install once with size and SHA-256 checks, missing asset fallback, status without paths")
}
