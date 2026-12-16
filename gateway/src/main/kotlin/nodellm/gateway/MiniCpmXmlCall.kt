package nodellm.gateway

import nodellm.core.ToolCall
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
private val TOOL_NAME = Regex("[a-z][a-z0-9_.]{0,63}")

/** The strict XML reading of one MiniCPM call region (a single `<function name=…>` with its `<param>` values). */
internal object MiniCpmXmlCall {
    /** A strict parse comes first; raw '<' or '&' in values (code, markup) is repaired only when that fails. */
    fun parse(region: String, ids: ToolCallIds): List<ToolCall> = try { calls(region, ids) } catch (strict: ToolProtocolError) {
        val escaped = ParameterValueRepair.escape(region)
            ?: throw ToolProtocolError(strict.clientMessage, "${strict.reason}; value repair found no closing </param> for a value")
        try { calls(escaped, ids) } catch (repaired: ToolProtocolError) {
            throw ToolProtocolError(repaired.clientMessage, "${strict.reason}; after value repair: ${repaired.reason}")
        }
    }

    private fun calls(text: String, ids: ToolCallIds): List<ToolCall> {
        // Only CDATA declarations are part of this protocol; DTD/entities are never accepted.
        val outsideCdata = StringBuilder()
        var cursor = 0
        while (cursor < text.length) {
            val start = text.indexOf("<![CDATA[", cursor)
            if (start < 0) { outsideCdata.append(text.substring(cursor)); break }
            outsideCdata.append(text.substring(cursor, start))
            val end = text.indexOf("]]>", start + 9)
            if (end < 0) throw ToolProtocolError("Truncated CDATA")
            cursor = end + 3
        }
        if (outsideCdata.count { it == '<' } > 16) throw ToolProtocolError("Too many tags in the call")
        if ("<!" in outsideCdata || "<?" in outsideCdata) throw ToolProtocolError("XML declarations are not allowed")
        val document = try {
            val factory = DocumentBuilderFactory.newInstance().apply { isExpandEntityReferences = false }
            val parser = factory.newDocumentBuilder().apply {
                setEntityResolver { _, _ -> throw SAXException("External entities forbidden") }
                setErrorHandler(object : DefaultHandler() {
                    override fun error(error: org.xml.sax.SAXParseException) { throw error }
                    override fun fatalError(error: org.xml.sax.SAXParseException) { throw error }
                })
            }
            parser.parse(InputSource(StringReader("<calls>$text</calls>")))
        } catch (error: Exception) { throw ToolProtocolError("Invalid or truncated XML call", "XML: ${error.message}") }
        val calls = elements(document.documentElement).map { function ->
            if (function.tagName != "function" || function.attributes.length != 1 || !function.hasAttribute("name"))
                throw ToolProtocolError("Invalid function name or attributes")
            val name = function.getAttribute("name")
            if (!name.matches(TOOL_NAME)) throw ToolProtocolError("Invalid tool name")
            val parameters = elements(function)
            // A complete call with no arguments is valid: the schema gate still refuses a tool that needs some (Work listing takes none).
            if (parameters.size > 4) throw ToolProtocolError("At most four string arguments are allowed")
            val arguments = parameters.associate { parameter ->
                if (parameter.tagName != "param" || parameter.attributes.length != 1 || !parameter.hasAttribute("name"))
                    throw ToolProtocolError("Invalid parameter")
                for (index in 0 until parameter.childNodes.length) {
                    if (parameter.childNodes.item(index).nodeType !in setOf(Node.TEXT_NODE, Node.CDATA_SECTION_NODE))
                        throw ToolProtocolError("Parameter value must be text")
                }
                parameter.getAttribute("name") to parameter.textContent
            }
            if (arguments.size != parameters.size) throw ToolProtocolError("Duplicate parameter")
            ToolCall(ids.next(), name, arguments)
        }
        if (calls.isEmpty() || calls.size > 4) throw ToolProtocolError("Too many calls in one turn")
        return calls
    }
    private fun elements(parent: Element): List<Element> = (0 until parent.childNodes.length).mapNotNull { index ->
        val child = parent.childNodes.item(index)
        when (child.nodeType) {
            Node.ELEMENT_NODE -> child as Element
            Node.TEXT_NODE -> if (child.textContent.isBlank()) null else throw ToolProtocolError("Text outside the XML call")
            else -> throw ToolProtocolError("XML node is not allowed")
        }
    }
}
