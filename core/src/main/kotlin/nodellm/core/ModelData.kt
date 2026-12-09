package nodellm.core

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Persisted metadata failures are not invalid HTTP parameters; never replace them with empty defaults. */
enum class ModelDataResource { LIBRARY, PRESET, PROJECTOR }
class ModelDataUnavailable(val resource: ModelDataResource, cause: Exception) : IOException(
    when(resource) {
        ModelDataResource.LIBRARY -> "The model library metadata cannot be read. Existing files were preserved. Restore a valid library backup before changing it."
        ModelDataResource.PROJECTOR -> "The projector associations cannot be read. Model files were preserved. Remove the association file or restore a backup."
        ModelDataResource.PRESET -> "A saved model preset cannot be read. Existing data was preserved. Restore a valid preset backup or explicitly replace the preset."
    },cause)

internal object ModelData {
    fun <T> read(file: File, resource: ModelDataResource, maximumBytes: Long, parse: (String) -> T): T = try {
        check(file.isFile && file.length() <= maximumBytes) { "Invalid metadata file or size" }
        val text=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(file.readBytes())).toString()
        parse(text)
    } catch (error: Exception) { throw ModelDataUnavailable(resource,error) }
}
