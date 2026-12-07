package app.absentmotion.fonts

object BundledFonts {
    @Volatile private var indexed: Set<String>? = null
    @Volatile private var folders: Map<String, Map<String, String>> = emptyMap()

    private fun index(names: Set<String>): Map<String, Map<String, String>> {
        if (indexed == names) return folders
        synchronized(this) {
            if (indexed == names) return folders
            val made = HashMap<String, MutableMap<String, String>>()
            for (name in names) {
                val slash = name.indexOf('/')
                if (slash <= 0) continue
                val folder = name.substring(0, slash)
                val file = name.substring(slash + 1)
                if (!file.startsWith("$folder-") || !file.endsWith(".ttf") || file.length <= folder.length + 4) continue
                made.getOrPut(folder) { HashMap() }[file.substring(folder.length + 1, file.length - 4)] = name
            }
            indexed = names
            folders = made
            return folders
        }
    }

    fun pick(font: FontName, names: Set<String>, exact: Boolean = true): String? {
        if (font.source != "googlefonts") return null
        val folder = FontName.assetFolder(font.family)
        val own = index(names)[folder] ?: return null
        val variant = when (font.weight) {
            400 -> if (font.italic) "Italic" else "Regular"
            700 -> if (font.italic) "BoldItalic" else "Bold"
            else -> null
        }
        variant?.let { own[it] }?.let { return it }
        (if (font.italic) own["VariableItalic"] else own["Variable"])?.let { return it }
        if (exact) return null
        var best: String? = null
        var distance = Int.MAX_VALUE
        for ((style, asset) in own) {
            if (style.endsWith("Italic") != font.italic) continue
            val weight = if ("Bold" in asset) 700 else 400
            val gap = kotlin.math.abs(weight - font.weight)
            if (gap < distance) {
                distance = gap
                best = asset
            }
        }
        if (best != null) return best
        for ((_, asset) in own) {
            val weight = if ("Bold" in asset) 700 else 400
            val gap = kotlin.math.abs(weight - font.weight)
            if (gap < distance) {
                distance = gap
                best = asset
            }
        }
        return best
    }
}
