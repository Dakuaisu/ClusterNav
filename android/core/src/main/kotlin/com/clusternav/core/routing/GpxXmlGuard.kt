package com.clusternav.core.routing

import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.LexicalHandler
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.SAXParserFactory

internal object GpxXmlGuard {
    private val DOCTYPE_BYTES = "<!doctype".toByteArray(Charsets.US_ASCII)
    private val ENTITY_BYTES = "<!entity".toByteArray(Charsets.US_ASCII)

    fun isSafeUtf8Xml(data: ByteArray): Boolean {
        if (data.isEmpty()) return false
        if (data.size >= 2) {
            val b0 = data[0].toInt() and 0xFF
            val b1 = data[1].toInt() and 0xFF
            if ((b0 == 0xFF && b1 == 0xFE) || (b0 == 0xFE && b1 == 0xFF)) return false
        }
        if (data.size >= 4) {
            val b0 = data[0].toInt() and 0xFF
            val b1 = data[1].toInt() and 0xFF
            val b2 = data[2].toInt() and 0xFF
            val b3 = data[3].toInt() and 0xFF
            if (b0 == 0x00 && b1 == 0x00 && b2 == 0xFE && b3 == 0xFF) return false
            if (b0 == 0xFF && b1 == 0xFE && b2 == 0x00 && b3 == 0x00) return false
        }
        val n = data.size
        val docLen = DOCTYPE_BYTES.size
        val entLen = ENTITY_BYTES.size
        var i = 0
        while (i < n) {
            val byte = data[i]
            if (byte == 0.toByte()) return false
            if (byte == '<'.code.toByte()) {
                if (i + docLen <= n && matchesAsciiLower(data, i, DOCTYPE_BYTES)) return false
                if (i + entLen <= n && matchesAsciiLower(data, i, ENTITY_BYTES)) return false
            }
            i++
        }
        return true
    }

    private fun matchesAsciiLower(haystack: ByteArray, offset: Int, needleLower: ByteArray): Boolean {
        for (j in 1 until needleLower.size) {
            val b = haystack[offset + j].toInt() and 0xFF
            val lower = if (b in 'A'.code..'Z'.code) b + 32 else b
            if (lower != (needleLower[j].toInt() and 0xFF)) return false
        }
        return true
    }

    fun parse(data: ByteArray, handler: DefaultHandler) {
        if (!isSafeUtf8Xml(data)) throw SAXException("Disallowed XML encoding or DTD")
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        for (feature in listOf(
            XMLConstants.FEATURE_SECURE_PROCESSING to true,
            "http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false,
            "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false
        )) {
            try {
                factory.setFeature(feature.first, feature.second)
            } catch (_: Exception) {
            }
        }
        val xmlReader = factory.newSAXParser().xmlReader
        xmlReader.entityResolver = EntityResolver { _, _ -> InputSource(StringReader("")) }
        xmlReader.dtdHandler = handler
        xmlReader.contentHandler = handler
        try {
            xmlReader.setProperty("http://xml.org/sax/properties/lexical-handler", RejectDtdLexicalHandler)
        } catch (_: Exception) {
        }
        xmlReader.parse(InputSource(ByteArrayInputStream(data)))
    }

    private object RejectDtdLexicalHandler : LexicalHandler {
        override fun startDTD(name: String?, publicId: String?, systemId: String?) {
            throw SAXException("DTD not allowed")
        }

        override fun endDTD() = Unit
        override fun startEntity(name: String?) = Unit
        override fun endEntity(name: String?) = Unit
        override fun startCDATA() = Unit
        override fun endCDATA() = Unit
        override fun comment(ch: CharArray?, start: Int, length: Int) = Unit
    }
}
