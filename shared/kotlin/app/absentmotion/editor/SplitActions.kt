package app.absentmotion.editor

import app.absentmotion.ai.AI_TAG
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.Scene
import app.absentmotion.ui.editor.panels.withMediaFill

internal fun Scene.withSplitParts(source: Layer?, parts: List<Pair<String, MediaDeclaration>>, groupId: Long, groupLabel: String, frame: Int, seconds: Int, atMs: Int): Scene {
    if (parts.isEmpty()) return this
    var scene = this
    val ids = LinkedHashSet<Long>()
    for ((name, media) in parts) {
        val id = Layer.newId()
        val layer = if (source != null) {
            Layer(source.node.copy(children = source.node.children.filterNot { it.name == AI_TAG })).withId(id).withMediaFill(media)
                .let { it.copy(node = it.node.with("label", name).with("parent", null).with("lock", null)) }
        } else {
            scene.imageLayer(media, frame, seconds)?.withId(id)?.let { it.copy(node = it.node.with("label", name)) } ?: continue
        }
        scene = scene.add(layer, listOf(media))
        ids += id
    }
    if (ids.isEmpty()) return this
    val grouped = scene.grouped(ids, null, groupId, groupLabel, atMs)
    if (source == null) return grouped
    val children = grouped.node.children.toMutableList()
    fun at(id: Long) = children.indexOfFirst { it.name in Scene.LAYER_TAGS && Layer(it).id == id }
    val group = at(groupId)
    if (group < 0 || at(source.id) < 0) return grouped
    val moving = children.removeAt(group)
    children.add(at(source.id) + 1, moving)
    return Scene(grouped.node.copy(children = children))
}

internal suspend fun EditorState.addSplitParts(context: android.content.Context, sourceId: Long?, sourceName: String, rotation: Int, files: List<Pair<String, java.io.File>>) {
    val medias = files.mapNotNull { (name, file) ->
        val declared = app.absentmotion.media.imageDeclaration(context, android.net.Uri.fromFile(file)) ?: return@mapNotNull null
        val kept = keepCopy(context, declared, always = true).takeIf { store.inMediaFolder(it.uri) } ?: return@mapNotNull null
        name to (if (sourceId == null && rotation != 0) MediaDeclaration(kept.node.with("orientation", "$rotation")) else kept)
    }
    if (medias.isEmpty()) return
    val source = sourceId?.let(scene::layer)
    val id = Layer.newId()
    val label = app.absentmotion.i18n.AppText.get(app.absentmotion.R.string.split_group, sourceName.ifBlank { app.absentmotion.i18n.AppText.get(app.absentmotion.R.string.split_layers_title) })
    oneStep { edit { it.withSplitParts(source, medias, id, label, frame, settings.defaultLayerDuration, sampleMs) } }
    if (scene.layer(id) != null) {
        MultiSelect.clear()
        selectedId = id
        panel = EditorPanel.Tools
    }
}
