package app.absentmotion.model

import app.absentmotion.R
import app.absentmotion.i18n.AppText
import app.absentmotion.platform.xmlParser
import org.xmlpull.v1.XmlPullParser
import java.io.OutputStream
import java.io.Reader
import java.io.Writer

data class XmlNode(
    val name: String,
    val attrs: Map<String, String> = emptyMap(),
    val children: List<XmlNode> = emptyList(),
    val text: String = "",
) {
    operator fun get(attr: String): String? = attrs[attr]

    internal class SceneCache {
        @Volatile var layers: List<Layer>? = null
        @Volatile var ids: Map<Long, XmlNode>? = null
        @Volatile var tracks: List<LayerTrack>? = null
        @Volatile var clocks: Map<Int, NestedClock>? = null
        @Volatile var media: List<MediaDeclaration>? = null
        @Volatile var mediaIndex: Map<String, MediaDeclaration>? = null
        @Volatile var mediaFill: MediaFill? = null
        @Volatile var mediaFillComputed: Boolean = false
    }

    @Volatile private var sceneCache: SceneCache? = null
    @Volatile private var hashCache: Int = 0

    internal fun sceneCache(): SceneCache = sceneCache ?: synchronized(this) {
        sceneCache ?: SceneCache().also { sceneCache = it }
    }

    override fun hashCode(): Int {
        val cached = hashCache
        if (cached != 0) return cached
        var h = name.hashCode()
        h = 31 * h + attrs.hashCode()
        h = 31 * h + children.hashCode()
        h = 31 * h + text.hashCode()
        if (h == 0) h = 1
        hashCache = h
        return h
    }

    override fun equals(other: Any?): Boolean = this === other || other is XmlNode &&
        name == other.name && attrs == other.attrs && children == other.children && text == other.text

    @Volatile internal var keyCache: List<Keyframe>? = null
    @Volatile internal var effectCache: List<XmlNode>? = null
    @Volatile private var editFlagsCache: Int = -1

    internal fun editFlags(): Int {
        val cached = editFlagsCache
        if (cached >= 0) return cached
        var flags = when {
            name == "embedScene" -> EDIT_FLAG_GROUPS
            name == "shape" && this["outlineShape"] != null -> EDIT_FLAG_OUTLINE
            name == "facepath" -> EDIT_FLAG_FACE
            name == "stabpath" -> EDIT_FLAG_STAB
            else -> 0
        }
        for (child in children) flags = flags or child.editFlags()
        editFlagsCache = flags
        return flags
    }
    internal fun layerList(): List<Layer> {
        val cache = sceneCache()
        return cache.layers ?: children.mapNotNull { if (it.name in Scene.LAYER_TAGS) Layer(it) else null }.also { cache.layers = it }
    }

    internal fun layerNode(id: Long): XmlNode? {
        val cache = sceneCache()
        return (cache.ids ?: HashMap<Long, XmlNode>().also { map ->
            for (child in children) if (child.name in Scene.LAYER_TAGS) map.putIfAbsent(child["id"]?.toLongOrNull() ?: 0L, child)
            cache.ids = map
        })[id]
    }

    fun child(name: String): XmlNode? = children.firstOrNull { it.name == name }

    fun with(attr: String, value: String?): XmlNode =
        copy(attrs = if (value == null) attrs - attr else attrs + (attr to value))

    fun withChild(name: String, node: XmlNode?): XmlNode {
        val index = children.indexOfFirst { it.name == name }
        return copy(
            children = when {
                node == null -> children.filterNot { it.name == name }
                index < 0 -> children + node
                else -> children.toMutableList().also { it[index] = node }
            },
        )
    }

    fun nodeCount(): Int = 1 + children.sumOf { it.nodeCount() }

    fun toXml(): String = buildString { writeXml(this) }

    fun writeXml(out: Appendable) {
        out.append("<?xml version='1.0' encoding='UTF-8' ?>\n")
        write(out, 0)
    }

    private fun write(out: Appendable, depth: Int) {
        out.append(Indent, 0, minOf(depth * 2, Indent.length))
        out.append('<').append(name)
        for ((key, value) in attrs) {
            out.append(' ').append(key).append("=\"")
            escape(out, value)
            out.append('"')
        }
        if (children.isEmpty() && text.isEmpty()) {
            out.append(" />\n")
            return
        }
        out.append('>')
        if (children.isEmpty()) {
            escape(out, text)
        } else {
            out.append('\n')
            for (child in children) child.write(out, depth + 1)
            out.append(Indent, 0, minOf(depth * 2, Indent.length))
        }
        out.append("</").append(name).append(">\n")
    }

    companion object {
        fun parse(xml: String, maxNodes: Int = Int.MAX_VALUE): XmlNode = parse(xml.reader(), maxNodes)

        fun parse(source: Reader, maxNodes: Int = Int.MAX_VALUE): XmlNode {
            val parser = xmlParser()
            parser.setInput(source)
            parser.startTag()
            return read(parser, 1, intArrayOf(maxNodes))
        }

        fun parseRoot(source: Reader): XmlNode {
            val parser = xmlParser()
            parser.setInput(source)
            parser.startTag()
            return XmlNode(parser.name, attributes(parser))
        }

        private fun XmlPullParser.startTag() {
            while (eventType != XmlPullParser.START_TAG) {
                if (eventType == XmlPullParser.END_DOCUMENT) throw IllegalArgumentException(AppText.get(R.string.xml_err_empty))
                next()
            }
        }

        private fun attributes(parser: XmlPullParser): Map<String, String> = when (val count = parser.attributeCount) {
            0 -> emptyMap()
            1 -> mapOf(parser.getAttributeName(0) to parser.getAttributeValue(0))
            else -> LinkedHashMap<String, String>(count + count / 3 + 1).apply {
                for (i in 0 until count) put(parser.getAttributeName(i), parser.getAttributeValue(i))
            }
        }

        private val Indent = " ".repeat(512)

        const val IMPORT_NODES = 500_000

        const val PROJECT_NODES = 2_000_000

        private const val MAX_DEPTH = 256

        private fun read(parser: XmlPullParser, depth: Int, budget: IntArray): XmlNode {
            if (depth > MAX_DEPTH) throw IllegalArgumentException(AppText.get(R.string.xml_err_too_deep, MAX_DEPTH.toString()))
            if (--budget[0] < 0) throw IllegalArgumentException(AppText.get(R.string.xml_err_too_many))
            val name = parser.name
            val attrs = attributes(parser)
            var children: ArrayList<XmlNode>? = null
            var text: StringBuilder? = null
            while (true) {
                when (parser.next()) {
                    XmlPullParser.START_TAG -> {
                        val kids = children ?: ArrayList<XmlNode>().also { children = it }
                        kids += read(parser, depth + 1, budget)
                        text = null
                    }
                    XmlPullParser.TEXT -> if (children == null) (text ?: StringBuilder().also { text = it }).append(parser.text)
                    XmlPullParser.END_TAG -> break
                    XmlPullParser.END_DOCUMENT -> throw IllegalArgumentException(AppText.get(R.string.xml_err_unexpected_end, name))
                }
            }
            val kids = children
            return if (kids == null) XmlNode(name, attrs, text = text?.toString().orEmpty()) else XmlNode(name, attrs, kids)
        }

        private val NeedsEscape = BooleanArray(128).also { table ->
            for (c in 0 until 128) table[c] = c < 0x20 || c == 34 || c == 38 || c == 60 || c == 62
        }

        private fun needsEscape(c: Char): Boolean =
            if (c.code < 128) NeedsEscape[c.code] else c == '\uFFFE' || c == '\uFFFF'

        private fun escape(out: Appendable, s: String) {
            var first = 0
            while (first < s.length && !needsEscape(s[first])) first++
            if (first == s.length) {
                appendRange(out, s, 0, s.length)
                return
            }
            var from = 0
            for (i in first until s.length) {
                val c = s[i]
                if (!needsEscape(c)) continue
                val entity = when (c) {
                    '&' -> "&amp;"
                    '<' -> "&lt;"
                    '>' -> "&gt;"
                    '"' -> "&quot;"
                    '\n' -> "&#10;"
                    '\r' -> "&#13;"
                    '\t' -> "&#9;"
                    else -> ""
                }
                appendRange(out, s, from, i)
                out.append(entity)
                from = i + 1
            }
            appendRange(out, s, from, s.length)
        }

        private fun appendRange(out: Appendable, s: String, start: Int, end: Int) {
            if (out is Writer) {
                var offset = start
                while (offset < end) {
                    val length = minOf(end - offset, 8192)
                    out.write(s, offset, length)
                    offset += length
                }
            } else {
                out.append(s, start, end)
            }
        }
    }
}

internal fun OutputStream.writeUtf8(write: (Writer) -> Unit) {
    val destination = object : OutputStream() {
        override fun write(value: Int) = this@writeUtf8.write(value)
        override fun write(bytes: ByteArray, offset: Int, length: Int) = this@writeUtf8.write(bytes, offset, length)
    }
    destination.bufferedWriter(Charsets.UTF_8).use(write)
}

internal class XmlByteCount : OutputStream() {
    var bytes = 0L
        private set
    override fun write(value: Int) { bytes++ }
    override fun write(bytes: ByteArray, offset: Int, length: Int) { this.bytes += length }
}

internal fun XmlNode.xmlBytes(): Long = XmlByteCount().also { count -> count.writeUtf8(::writeXml) }.bytes

internal const val EDIT_FLAG_GROUPS = 1
internal const val EDIT_FLAG_OUTLINE = 2
internal const val EDIT_FLAG_FACE = 4
internal const val EDIT_FLAG_STAB = 8
