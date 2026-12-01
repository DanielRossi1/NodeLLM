package nodellm.gateway

import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.XMLReader
import org.xml.sax.ext.LexicalHandler
import org.xml.sax.helpers.DefaultHandler
import java.io.InputStream
import javax.xml.XMLConstants
import javax.xml.parsers.ParserConfigurationException
import javax.xml.parsers.SAXParserFactory

/** Parses untrusted office XML. Refusal is by parser feature AND by lexical event, so the encoding of the bytes does not matter;
 *  any guard that cannot be set fails closed instead of being skipped. */
object SafeXml {
    private const val DISALLOW_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl"
    private const val EXTERNAL_GENERAL = "http://xml.org/sax/features/external-general-entities"
    private const val EXTERNAL_PARAMETER = "http://xml.org/sax/features/external-parameter-entities"
    private const val LOAD_EXTERNAL_DTD = "http://apache.org/xml/features/nonvalidating/load-external-dtd"
    private const val LEXICAL_HANDLER = "http://xml.org/sax/properties/lexical-handler"
    private val FEATURES = mapOf(
        XMLConstants.FEATURE_SECURE_PROCESSING to true, DISALLOW_DOCTYPE to true,
        EXTERNAL_GENERAL to false, EXTERNAL_PARAMETER to false, LOAD_EXTERNAL_DTD to false,
    )

    fun parse(input: InputStream, content: DefaultHandler) {
        val reader = guardedReader()
        reader.contentHandler = content
        try {
            reader.parse(InputSource(input))
        } catch (_: SAXException) {
            throw DocumentRejected("The document XML is malformed or uses declarations that are not allowed.")
        }
    }

    private fun guardedReader(): XMLReader {
        val factory = SAXParserFactory.newInstance()
        val reader = try {
            factory.isNamespaceAware = false
            factory.isValidating = false
            factory.isXIncludeAware = false
            factory.newSAXParser().xmlReader
        } catch (error: Exception) {
            throw unsafe(error)
        }
        try {
            for ((feature, value) in FEATURES) reader.setFeature(feature, value)
            reader.setProperty(LEXICAL_HANDLER, DoctypeRefusal)
        } catch (error: Exception) {
            throw unsafe(error)
        }
        return reader
    }

    private fun unsafe(error: Exception) = DocumentRejected("The XML parser cannot be configured safely: ${error.javaClass.simpleName}.")

    /** Lexical events report DOCTYPE even when the feature is ignored by a parser, so the refusal does not depend on the feature alone. */
    private object DoctypeRefusal : LexicalHandler {
        override fun startDTD(name: String?, publicId: String?, systemId: String?) =
            throw DocumentRejected("XML declarations are not allowed in the document.")
        override fun endDTD() {}
        override fun startEntity(name: String?) {}
        override fun endEntity(name: String?) {}
        override fun startCDATA() {}
        override fun endCDATA() {}
        override fun comment(ch: CharArray?, start: Int, length: Int) {}
    }
}
