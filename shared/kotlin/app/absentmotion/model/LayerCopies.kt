package app.absentmotion.model

private val SiblingRefAttrs = arrayOf("noiseId", "pathLayer")

fun copyLayers(
    layers: List<Layer>, startTime: Int? = null, preserveOutsideParents: Boolean = false,
    move: (Layer, Int) -> Layer = { layer, start -> layer.movedTo(start) }, newId: () -> Long = Layer::newId,
): List<Layer> {
    val ids = mutableMapOf<Long, Long>()
    fun collect(node: XmlNode) {
        if (node.name in Scene.LAYER_TAGS) node["id"]?.toLongOrNull()?.let { ids.getOrPut(it, newId) }
        node.children.forEach(::collect)
    }
    layers.forEach { collect(it.node) }
    fun remap(node: XmlNode): XmlNode {
        var attrs: LinkedHashMap<String, String>? = null
        fun change(name: String, value: String?) {
            if (value == (attrs ?: node.attrs)[name]) return
            val map = attrs ?: LinkedHashMap(node.attrs).also { attrs = it }
            if (value == null) map.remove(name) else map[name] = value
        }
        if (node.name in Scene.LAYER_TAGS) {
            node["id"]?.toLongOrNull()?.let { change("id", ids[it]?.toString()) }
            node["parent"]?.toLongOrNull()?.let { change("parent", ids[it]?.toString() ?: node["parent"].takeIf { preserveOutsideParents }) }
            for (name in SiblingRefAttrs) node[name]?.toLongOrNull()?.let(ids::get)?.let { change(name, it.toString()) }
            for (slot in MotionSlot.entries) {
                val record = MotionRecord.parse(node[slot.attr])?.takeIf { it.transition } ?: continue
                ids[record.partner]?.let { change(slot.attr, record.copy(partner = it).toString()) }
            }
        }
        if (node.name == "valueLink") node["layer"]?.toLongOrNull()?.let { id -> ids[id]?.let { change("layer", "$it") } }
        val old = node.children
        var kids: ArrayList<XmlNode>? = null
        for (i in old.indices) {
            val child = old[i]
            val mapped = remap(child)
            if (mapped !== child && kids == null) kids = ArrayList(old.subList(0, i))
            kids?.add(mapped)
        }
        if (attrs == null && kids == null) return node
        return node.copy(attrs = attrs ?: node.attrs, children = kids ?: old)
    }
    val shift = if (startTime == null || layers.isEmpty()) 0 else startTime - layers.minOf { it.startTime }
    return layers.map { move(Layer(remap(it.node)), it.startTime + shift) }
}

internal fun Scene.withCopiedLayerIds(): Scene {
    val copies = copyLayers(layers).iterator()
    return Scene(node.copy(children = node.children.map { if (it.name in Scene.LAYER_TAGS) copies.next().node else it }))
}

internal fun XmlNode.layerIds(): List<Long> = buildList {
    fun collect(node: XmlNode) {
        if (node.name in Scene.LAYER_TAGS) node["id"]?.toLongOrNull()?.let(::add)
        node.children.forEach(::collect)
    }
    collect(this@layerIds)
}

internal fun XmlNode.duplicateLayerIds(): Boolean {
    val seen = HashSet<Long>()
    fun collect(node: XmlNode): Boolean {
        if (node.name in Scene.LAYER_TAGS) {
            val id = node["id"]?.toLongOrNull()
            if (id != null && id != 0L && !seen.add(id)) return true
        }
        return node.children.any(::collect)
    }
    return collect(this)
}

internal fun XmlNode.withUniqueLayerIds(taken: Set<Long> = emptySet(), ids: Set<Long>? = null): XmlNode {
    val used = HashSet(taken).apply { if (ids == null) addAll(layerIds()) else addAll(ids) }
    val seen = HashSet(taken)
    var next = used.maxOrNull() ?: 9_999_999L
    fun scene(node: XmlNode): XmlNode {
        val owners = HashMap<Long, Long>()
        val was = HashMap<Long, Long>()
        val renumbered = node.children.map { child ->
            if (child.name !in Scene.LAYER_TAGS) return@map child
            val old = child["id"]?.toLongOrNull()?.takeIf { it != 0L }
            val id = if (old != null && seen.add(old)) old else generateSequence { ++next }.first { used.add(it) }
            if (old != null) owners.putIfAbsent(old, id)
            if (old != null && id != old) was[id] = old
            if (id == old) child else child.with("id", "$id")
        }
        return node.copy(children = renumbered.map { child ->
            if (child.name !in Scene.LAYER_TAGS) return@map child
            val parent = child["parent"]?.toLongOrNull()?.let(owners::get)
            val linked = (if (parent == null || child["parent"] == "$parent") child else child.with("parent", "$parent")).withSiblingRefs(owners::get)
                .with("noiseId", child["noiseId"] ?: child["id"]?.toLongOrNull()?.let(was::get)?.toString())
            if (linked.name == "embedScene") linked.child("scene")?.let { linked.withChild("scene", scene(it)) } ?: linked else linked
        })
    }
    return scene(this)
}

internal fun XmlNode.withSiblingRefs(map: (Long) -> Long?): XmlNode {
    var result = this
    for (name in listOf("noiseId", "pathLayer")) this[name]?.toLongOrNull()?.let(map)?.let { result = result.with(name, it.toString()) }
    for (slot in MotionSlot.entries) MotionRecord.parse(this[slot.attr])?.takeIf { it.transition }?.let { record ->
        map(record.partner)?.let { result = result.with(slot.attr, record.copy(partner = it).toString()) }
    }
    return result
}
