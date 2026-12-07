package app.absentmotion.effects

import android.graphics.ImageDecoder
import android.graphics.drawable.Drawable
import app.absentmotion.R
import app.absentmotion.i18n.currentLanguage
import app.absentmotion.platform.Context
import app.absentmotion.ui.editor.foldedSearchText
import app.absentmotion.ui.editor.matchesSearch
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

val EffectCategories: List<Pair<String, String>> = EffectCatalog.Categories.toList() + (if (app.absentmotion.platform.PlatformFeatures.ai) listOf("ai" to "AI") else emptyList()) + listOf("ae" to "After Effects")

data class EffectCatalog(
    val definitions: List<EffectDefinition> = emptyList(),
    val message: String? = null,
    private val open: ((String) -> InputStream)? = null,
    val newest: Set<String> = emptySet(),
    val categoryNames: Map<String, String> = emptyMap(),
    private val addedPictures: Map<String, java.io.File> = emptyMap(),
    private val shownAddedEffects: Set<String> = emptySet(),
    internal val shownAddedCreators: Set<String> = emptySet(),
) {
    private val byId: Map<String, EffectDefinition> by lazy {
        HashMap<String, EffectDefinition>(definitions.size).also { map -> for (effect in definitions) map.putIfAbsent(effect.id, effect) }
    }

    fun find(id: String): EffectDefinition? = byId[id]

    fun isNew(effect: EffectDefinition): Boolean = effect.since in newest

    private val tiles: List<EffectDefinition> by lazy { definitions + definitions.flatMap { it.shortcutTiles() } }

    private val listedAll: List<EffectDefinition> by lazy { listedIn(null) }
    private val listedByCategory = ConcurrentHashMap<String, List<EffectDefinition>>()

    private fun listedIn(category: String?): List<EffectDefinition> = tiles.filter {
        when {
            category == null -> true
            category == AddedEffectCategory -> it.isAdded
            it.isAdded -> category == it.category && isShownInCategory(it)
            else -> it.category == category || category in it.alsoIn || (category == "new" && isNew(it))
        }
    }

    fun listed(category: String? = null): List<EffectDefinition> =
        if (category == null) listedAll else listedByCategory.computeIfAbsent(category) { listedIn(it) }

    internal fun isShownInCategory(effect: EffectDefinition) = effect.category != null && effect.id in shownAddedEffects

    internal fun placeAddedEffect(store: AddedEffectStore, id: String, show: Boolean): EffectCatalog {
        if (show && find(id)?.let { it.isAdded && it.category in Categories } != true) return this
        return savePlacement(store, if (show) shownAddedEffects + id else shownAddedEffects - id, shownAddedCreators)
    }

    internal fun placeAddedCreator(store: AddedEffectStore, slug: String, show: Boolean): EffectCatalog {
        if (show && definitions.none { it.isAdded && it.addedCreator == slug }) return this
        return savePlacement(store, shownAddedEffects, if (show) shownAddedCreators + slug else shownAddedCreators - slug)
    }

    internal fun clearAddedPlacement(store: AddedEffectStore, effect: EffectDefinition): EffectCatalog {
        val creators = if (definitions.any { it.isAdded && it.addedCreator == effect.addedCreator }) {
            shownAddedCreators
        } else shownAddedCreators - effect.addedCreator
        return savePlacement(store, shownAddedEffects - effect.id, creators)
    }

    private fun savePlacement(store: AddedEffectStore, effects: Set<String>, creators: Set<String>): EffectCatalog {
        if (effects == shownAddedEffects && creators == shownAddedCreators) return this
        store.savePlacement(effects, creators)
        return copy(shownAddedEffects = effects, shownAddedCreators = creators)
    }

    fun search(query: String): List<EffectDefinition> {
        val foldedQuery = foldedSearchText(query.trim())
        val (named, rest) = tiles.partition { e -> matchesSearch(query, e.name) || e.aliases.any { matchesSearch(query, it) } }
        val ranks = HashMap<EffectDefinition, Int>(named.size)
        for (effect in named) {
            var rank = searchRankFolded(foldedQuery, effect.name)
            for (alias in effect.aliases) if (rank > 0) rank = minOf(rank, searchRankFolded(foldedQuery, alias))
            ranks[effect] = rank
        }
        val byName = named.map { e -> Triple(e, ranks[e] ?: 3, e.name.lowercase(Locale.ROOT)) }
            .sortedWith(compareBy({ it.first.category == "ae" }, { it.second }, { it.third }))
            .map { it.first }
        return byName + rest.filter { matchesSearch(query, it.name, it.description, *it.aliases.toTypedArray()) }
            .map { it to it.name.lowercase(Locale.ROOT) }
            .sortedWith(compareBy { it.second })
            .map { it.first }
    }

    val categories: List<Pair<String, String>> by lazy {
        (EffectCategories.take(Categories.size) + (if (definitions.any(::isNew)) listOf("new" to "New") else emptyList()) + EffectCategories.drop(Categories.size))
            .map { (k, v) -> k to (categoryNames[k] ?: v) }
    }

    fun aeVendors(): List<Pair<String, String>> = AeVendors.map { (key, name) -> key to (categoryNames[key] ?: name) }

    fun aeGroups(vendor: String? = null): List<Pair<String, String>> = AeGroups.filterKeys { key ->
        definitions.any { it.category == "ae" && it.group == key && (vendor == null || it.vendor == vendor) }
    }.map { (key, name) -> key to (categoryNames[key] ?: name) }

    internal fun withAdded(store: AddedEffectStore): EffectCatalog {
        val pictures = mutableMapOf<String, java.io.File>()
        val added = store.definitions().map { effect ->
            fun path(file: java.io.File, extension: String) = file.takeIf { it.isFile }?.let {
                "added/${effect.key}/${it.lastModified()}-${it.length()}.$extension".also { path -> pictures[path] = it }
            }
            effect.copy(addedPicture = path(store.picture(effect.key), "webp"), addedHero = path(store.hero(effect.key), "hero.webp"))
        }
        return copy(definitions = definitions.filterNot { it.isAdded } + added, addedPictures = pictures,
            shownAddedEffects = store.shownEffects, shownAddedCreators = store.shownCreators)
    }

    fun bytes(path: String?): ByteArray? = path?.let { p -> runCatching { (addedPictures[p]?.inputStream() ?: open?.invoke(p))?.use { it.readBytes() } }.getOrNull() }

    fun drawable(path: String?): Drawable? = bytes(path)?.let { bytes ->
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeDrawable(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes)))
            else android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { android.graphics.drawable.BitmapDrawable(null, it) }
        }.getOrNull()
    }

    fun loadInto(load: (String) -> String): EffectCatalog {
        val status = definitions.associate { it.id to load(it.runtimeXml()).substringBefore('\n') }
        return withStatuses(status)
    }

    fun withStatuses(status: Map<String, String>): EffectCatalog =
        copy(definitions = definitions.map { it.copy(status = status[it.id] ?: it.status) })

    fun withRuntimeStatusFrom(previous: EffectCatalog): EffectCatalog {
        if (message != null && previous.definitions.isNotEmpty()) return previous
        val status = previous.definitions.associate { it.id to it.status }
        return copy(definitions = definitions.filterNot { it.isAdded }.map { it.copy(status = status[it.id] ?: it.status) } +
            previous.definitions.filter { it.isAdded }, addedPictures = previous.addedPictures,
            shownAddedEffects = previous.shownAddedEffects, shownAddedCreators = previous.shownAddedCreators)
    }

    companion object {
        val Categories = linkedMapOf("color" to "Color & Light", "drawing" to "Drawing & Edge", "blur" to "Blur", "distort" to "Distortion/Warp",
            "procedural" to "Procedural", "3d" to "3D", "move" to "Move/Transform", "repeat" to "Repeat", "key" to "Matte/Mask/Key",
            "opacity" to "Opacity/Visibility", "text" to "Text", "other" to "Other")

        val AeGroups = linkedMapOf("aecolor" to "Color Correction", "aetone" to "Color & Tone", "aeshake" to "Shakes", "aeblur" to "Blur & Glow", "aeglow" to "Glow & Lighting", "aedistort" to "Distort & Warp", "aetime" to "Time & Motion", "aestylize" to "Stylize", "aenoise" to "Generate & Noise", "aekey" to "Keying")

        val AeVendors = linkedMapOf(EffectDefinition.SapphireVendor to "Sapphire", EffectDefinition.DefaultVendor to "After Effects",
            EffectDefinition.CycoreVendor to "CyCoreFX HD")

        fun read(context: Context): EffectCatalog {
            val tag = currentLanguage(context).tag
            app.absentmotion.i18n.LanguagePacks.prepare(context, tag)
            return parse(tag) { app.absentmotion.i18n.LanguagePacks.open(context, tag, "effects/$it") }
                .let { if (it.message != null) it.copy(message = context.getString(R.string.effects_not_loaded)) else it }
                .withAdded(AddedEffectStore(context))
        }

        fun parse(language: String = "en", open: (String) -> InputStream): EffectCatalog = runCatching {
            fun text(path: String) = open(path).bufferedReader().use { it.readText() }
            val keys = JSONArray(text("index.json"))
            val definitions = List(keys.length()) { keys.getString(it) }.mapNotNull { key ->
                runCatching { EffectDefinition.parse(JSONObject(text("$key.json")), open) }.getOrNull()
            }
            val releases = runCatching { JSONArray(text("releases.json")).let { a -> List(a.length()) { a.getString(it) } } }.getOrDefault(emptyList())
            val catalog = EffectCatalog(definitions, open = open, newest = (definitions.mapNotNull { it.since } + definitions.flatMap { it.shortcuts }.mapNotNull { it.since }).let { since -> newestLine(releases + since, since) })
            if (language == "en") catalog else runCatching { catalog.translated(JSONObject(text("i18n/$language.json"))) }.getOrDefault(catalog)
        }.getOrElse { EffectCatalog(message = "The effects could not be loaded") }
    }
}

fun EffectCatalog.translated(json: JSONObject): EffectCatalog {
    val effects = json.optJSONObject("effects") ?: JSONObject()
    val names = json.optJSONObject("categories")
    return copy(
        categoryNames = names?.keys()?.asSequence()?.associateWith { names.getString(it) }.orEmpty(),
        definitions = definitions.map { d -> effects.optJSONObject(d.key)?.let(d::translated) ?: d },
    )
}

private fun EffectDefinition.translated(json: JSONObject): EffectDefinition {
    val params = json.optJSONObject("params") ?: JSONObject()
    val presetNames = json.optJSONObject("presets") ?: JSONObject()
    return copy(
        name = json.optString("name").ifBlank { name },
        description = json.optString("description").ifBlank { description },
        aliases = (json.optJSONArray("aliases")?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty() + aliases + name).filter { it.isNotBlank() }.distinct(),
        params = this.params.map { p ->
            val t = params.optJSONObject(p.id) ?: return@map p
            val options = t.optJSONArray("options")?.let { a -> List(a.length()) { a.optString(it) } }
            p.copy(
                label = t.optString("label").ifBlank { p.label },
                options = if (options != null && options.size == p.options.size && options.none { it.isBlank() }) options else p.options,
            )
        },
        presets = presets.map { it.copy(name = presetNames.optString(it.slug).ifBlank { it.name }) },
        shortcuts = shortcuts.map { s ->
            json.optJSONObject("shortcuts")?.optJSONObject(s.key)?.let { t ->
                s.copy(name = t.optString("name").ifBlank { s.name }, description = t.optString("description").ifBlank { s.description })
            } ?: s
        },
    )
}

internal fun searchRank(query: String, name: String): Int = searchRankFolded(foldedSearchText(query.trim()), name)

private fun searchRankFolded(foldedQuery: String, name: String): Int {
    if (foldedQuery.isEmpty()) return 3
    val foldedName = foldedSearchText(name.trim())
    return when {
        foldedName == foldedQuery -> 0
        foldedName.startsWith(foldedQuery) -> 1
        startsWord(foldedName, foldedQuery) -> 2
        else -> 3
    }
}

private fun startsWord(text: String, prefix: String): Boolean {
    if (text.startsWith(prefix)) return true
    for (index in 1 until text.length) {
        if (text[index - 1] in " -/(" && text.startsWith(prefix, index)) return true
    }
    return false
}

internal fun newestLine(versions: List<String>, within: List<String> = versions): Set<String> {
    fun line(version: String) = version.split('.').let { (it.getOrNull(0)?.toIntOrNull() ?: -1) to (it.getOrNull(1)?.toIntOrNull() ?: 0) }
    val top = within.map(::line).maxWithOrNull(compareBy({ it.first }, { it.second })) ?: return emptySet()
    return versions.filterTo(HashSet()) { line(it) == top }
}
