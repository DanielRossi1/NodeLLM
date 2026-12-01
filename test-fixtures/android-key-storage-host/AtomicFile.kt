package android.util
import java.io.File
import java.io.FileOutputStream
/** Stand-in transaction only: not Android AtomicFile recovery/durability. */
class AtomicFile(val baseFile: File) {
    companion object { var failStart = false; var failFinish = false; var starts = 0 }
    private val next = File(baseFile.path + ".new")
    fun openRead() = baseFile.inputStream()
    fun startWrite(): FileOutputStream {
        starts++
        check(!failStart) { "Injected start failure" }
        return next.outputStream()
    }
    fun finishWrite(output: FileOutputStream) {
        output.close(); check(!failFinish) { "Injected finish failure" }
        check(next.renameTo(baseFile))
    }
    fun failWrite(output: FileOutputStream) { output.close(); next.delete() }
}
