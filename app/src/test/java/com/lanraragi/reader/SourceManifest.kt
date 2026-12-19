package com.lanraragi.reader

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The app's source AndroidManifest.xml as a DOM, for tests that pin what it
 * declares (component names, exported flags). The file is found from the
 * working directory upwards, so the test runs from the module or the root.
 */
object SourceManifest {
    const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

    private val candidates = listOf("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml")

    val file: File by lazy {
        generateSequence(File("").absoluteFile) { it.parentFile }
            .flatMap { dir -> candidates.asSequence().map { File(dir, it) } }
            .firstOrNull { it.isFile }
            ?: throw AssertionError("no app AndroidManifest.xml at or above ${File("").absolutePath}")
    }

    fun document(): Document =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file)

    fun application(): Element = document().getElementsByTagName("application").item(0) as Element

    /** Every `<tag>` element of the application, e.g. "activity", "activity-alias", "service", "receiver". */
    fun components(tag: String): List<Element> = application().elements(tag)

    /** The one `<tag android:name="name">`; fails the test when it is not there. */
    fun component(tag: String, name: String): Element =
        components(tag).singleOrNull { it.android("name") == name }
            ?: throw AssertionError("<$tag android:name=\"$name\"> is not in the manifest")
}

/** The `android:` attribute, "" when absent. */
fun Element.android(attribute: String): String = getAttributeNS(SourceManifest.ANDROID_NS, attribute)

/** Descendant `<tag>` elements. */
fun Element.elements(tag: String): List<Element> {
    val nodes = getElementsByTagName(tag)
    return (0 until nodes.length).map { nodes.item(it) as Element }
}
