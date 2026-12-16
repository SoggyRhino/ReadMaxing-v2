package com.readmaxing.epub

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.InputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

class XmlDocument private constructor(
    private val document: Document,
) {
    val root: XmlElement
        get() = XmlElement(document.documentElement)

    companion object {
        @JvmStatic
        fun parse(bytes: ByteArray): XmlDocument {
            return parse(ByteArrayInputStream(bytes))
        }

        @JvmStatic
        fun parse(xml: String): XmlDocument {
            return parse(xml.toByteArray(Charsets.UTF_8))
        }

        @JvmStatic
        fun parse(inputStream: InputStream): XmlDocument {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isValidating = false
                runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
                runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", false) }
            }
            val doc = inputStream.use { factory.newDocumentBuilder().parse(it) }
            return XmlDocument(doc)
        }
    }
}

class XmlElement internal constructor(
    private val element: Element,
) {
    val localName: String
        get() = element.localName ?: element.tagName.substringAfter(':')

    val tagName: String
        get() = element.tagName

    val prefix: String?
        get() = element.prefix

    val namespaceUri: String?
        get() = element.namespaceURI

    val text: String
        get() = element.textContent?.trim().orEmpty()

    fun attr(name: String): String? {
        if (!element.hasAttribute(name)) return null
        return element.getAttribute(name).takeIf { it.isNotBlank() }
    }

    fun attrNS(namespaceUri: String, localName: String): String? {
        if (!element.hasAttributeNS(namespaceUri, localName)) return null
        return element.getAttributeNS(namespaceUri, localName).takeIf { it.isNotBlank() }
    }

    fun children(localName: String? = null): List<XmlElement> {
        val result = mutableListOf<XmlElement>()
        var child: Node? = element.firstChild
        while (child != null) {
            if (child is Element) {
                val childLocal = child.localName ?: child.tagName.substringAfter(':')
                if (localName == null || childLocal == localName) {
                    result.add(XmlElement(child))
                }
            }
            child = child.nextSibling
        }
        return result
    }

    fun firstChild(localName: String? = null): XmlElement? {
        var child: Node? = element.firstChild
        while (child != null) {
            if (child is Element) {
                val childLocal = child.localName ?: child.tagName.substringAfter(':')
                if (localName == null || childLocal == localName) {
                    return XmlElement(child)
                }
            }
            child = child.nextSibling
        }
        return null
    }

    fun descendants(localName: String? = null): List<XmlElement> {
        val result = mutableListOf<XmlElement>()
        fun collect(node: Element) {
            var child: Node? = node.firstChild
            while (child != null) {
                if (child is Element) {
                    val childLocal = child.localName ?: child.tagName.substringAfter(':')
                    if (localName == null || childLocal == localName) {
                        result.add(XmlElement(child))
                    }
                    collect(child)
                }
                child = child.nextSibling
            }
        }
        collect(element)
        return result
    }

    fun firstDescendant(localName: String? = null): XmlElement? {
        fun find(node: Element): XmlElement? {
            var child: Node? = node.firstChild
            while (child != null) {
                if (child is Element) {
                    val childLocal = child.localName ?: child.tagName.substringAfter(':')
                    if (localName == null || childLocal == localName) {
                        return XmlElement(child)
                    }
                    find(child)?.let { return it }
                }
                child = child.nextSibling
            }
            return null
        }
        return find(element)
    }
}
