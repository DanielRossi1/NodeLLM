@file:Suppress("UNUSED_PARAMETER")
package android.util

import java.io.File
import java.io.FileOutputStream

/** Import is outside this host test; attempts fail explicitly. */
class AtomicFile(file: File) {
    fun startWrite(): FileOutputStream = error("Unexpected import")
    fun finishWrite(output: FileOutputStream): Unit = error("Unexpected import")
    fun failWrite(output: FileOutputStream): Unit = error("Unexpected import")
}
