package nodellm.android

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import nodellm.gateway.AttachmentLimits
import nodellm.gateway.AttachmentPreparer
import nodellm.gateway.DocumentRejected
import nodellm.gateway.ExtractedText
import nodellm.gateway.ImageLimits
import nodellm.gateway.PreparedImage
import java.io.File

/** Android preparation: PDF text with PdfBox and bounded image decoding. Images stay unusable for chat until a vision runtime is verified. */
class AndroidAttachmentPreparer(context: Context, private val vision: () -> String? = { VISION_UNAVAILABLE }) : AttachmentPreparer {
    private val application = context.applicationContext
    private val initialized by lazy { PDFBoxResourceLoader.init(application) }

    /** Production keeps the default: images stay unusable until the node offers image input. Only a test passes its own check. */
    override fun visionUnavailable() = vision()

    override fun image(file: File, output: File, limits: ImageLimits): PreparedImage = AndroidImageDecoder.prepare(file, output, limits)

    override fun pdf(file: File, limits: AttachmentLimits): ExtractedText {
        initialized
        val document = try { PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()) }
            catch (_: com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException) { throw DocumentRejected("The PDF is password protected.") }
            catch (_: java.io.IOException) { throw DocumentRejected("The PDF is damaged or unreadable.") }
        return document.use {
            if (it.numberOfPages > limits.pages) throw DocumentRejected("The PDF exceeds ${limits.pages} pages.")
            val stripper = PDFTextStripper().apply { sortByPosition = true }
            val text = StringBuilder()
            for (page in 1..it.numberOfPages) {
                stripper.startPage = page; stripper.endPage = page
                text.append(stripper.getText(it))
                if (text.length > limits.characters) throw DocumentRejected("The PDF exceeds ${limits.characters / 1000} thousand text characters.")
            }
            val extracted = text.toString().replace("\r\n", "\n").trim()
            if (extracted.isEmpty()) throw DocumentRejected("The PDF has no selectable text: scanned pages are not supported.")
            if (extracted.length > limits.characters) throw DocumentRejected("The PDF exceeds ${limits.characters / 1000} thousand text characters.")
            ExtractedText(extracted, it.numberOfPages)
        }
    }

    companion object { const val VISION_UNAVAILABLE = "The active model does not accept images." }
}
