package com.galaxyrio.gracelauncher.assistant.eval

import com.galaxyrio.gracelauncher.R
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Host stand-in for `Context.getString`: the app's real `values/strings.xml`, so notices match the shipped wording. */
internal class AppStrings private constructor(private val names: Map<Int, String>, private val values: Map<String, String>) : (Int) -> String {
    override fun invoke(id: Int): String = values.getValue(names.getValue(id))

    companion object {
        fun load(xml: File): AppStrings {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml)
            val nodes = doc.getElementsByTagName("string")
            val values = (0 until nodes.length).map { nodes.item(it) }.associate { n ->
                n.attributes.getNamedItem("name").nodeValue to unescape(n.textContent.trim().removeSurrounding("\""))
            }
            val names = R.string::class.java.fields.filter { it.type == Int::class.javaPrimitiveType }.associate { it.getInt(null) to it.name }
            return AppStrings(names, values)
        }

        private fun unescape(s: String) = s.replace("\\n", "\n").replace("\\'", "'").replace("\\\"", "\"").replace("\\@", "@").replace("\\?", "?").replace("\\\\", "\\")
    }
}
