package app.absentmotion.ui.editor

import app.absentmotion.editor.EditHistory
import app.absentmotion.editor.childFrame
import app.absentmotion.editor.deleteAcrossGroups
import app.absentmotion.editor.focused
import app.absentmotion.editor.hostFrame
import app.absentmotion.editor.selectionPaths
import app.absentmotion.editor.place
import app.absentmotion.model.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineTreeTest {
    private val scene = Scene.parse("""<scene fps="60" width="800" height="600" totalTime="7999">
        <shape id="9" startTime="0" endTime="7999"/>
        <embedScene id="1" startTime="1000" endTime="3999">
            <transform><location value="400,300,0"/></transform>
            <scene fps="30" width="200" height="100" totalTime="2999" retime="off">
                <shape id="2" startTime="500" endTime="1499" custom="keep">
                    <transform><location value="120,60,0"/></transform>
                </shape>
                <embedScene id="3" startTime="500" endTime="2499" inTime="100" speed="2">
                    <scene fps="60" width="100" height="100" totalTime="4999" retime="off">
                        <shape id="4" startTime="400" endTime="1399"/>
                    </scene>
                </embedScene>
            </scene>
        </embedScene>
        <embedScene id="5" startTime="4000" endTime="6999">
            <transform><location value="500,200,0"/><scale value="2,2"/><rotation value="90"/></transform>
            <scene width="100" height="100" fps="60" totalTime="2999" retime="off">
                <shape id="6" startTime="0" endTime="2999"/>
            </scene>
        </embedScene>
    </scene>""")
    private val expanded = setOf(1L, 3L, 5L)
    private val tree = TimelineTree(scene, expanded)

    @Test fun nestedRowsFollowTheirGroupInDisplayOrder() {
        assertEquals(listOf(5L, 1L, 9L), TimelineTree(scene, emptySet()).items.map { it.layer.id })
        assertEquals(listOf(5L, 6L, 1L, 3L, 4L, 2L, 9L), tree.items.map { it.layer.id })
        assertEquals(listOf(5L, 1L, 3L, 2L, 9L), TimelineTree(scene, setOf(1L)).items.map { it.layer.id })
        val child = tree.byId.getValue(4)
        assertEquals(1600, child.layer.startTime)
        assertEquals(2099, child.layer.endTime)
        assertEquals(400f, child.local(1600f), 0.001f)
    }

    @Test fun moveAndTrimUseChildFramesAndPreserveOuterTiming() {
        val child = tree.byId.getValue(4)
        val next = child.move(scene, 1800f)
        assertEquals(800, next.focused(child.path)!!.layer(4)!!.startTime)
        assertEquals(400, scene.focused(child.path)!!.layer(4)!!.startTime)
        val right = child.trim(scene, scene, false, 1900f)
        assertEquals(999, right.focused(child.path)!!.layer(4)!!.endTime)
        val left = child.trim(scene, scene, true, 1700f)
        assertEquals(600, left.focused(child.path)!!.layer(4)!!.startTime)
        assertEquals(4999, left.focused(child.path)!!.totalTime)
        assertEquals(3999, left.layer(1)!!.endTime)
    }

    @Test fun reordersOnlySiblings() {
        val next = tree.drop(2, 3, false, 1800)
        assertEquals(listOf(3L, 2L), next.layer(1)!!.nested!!.layers.map { it.id })
        assertEquals(scene.layers.map { it.id }, next.layers.map { it.id })
    }

    @Test fun transferInheritsTimingAndPreservesCanvasPosition() {
        val next = tree.drop(2, 5, true, 1800)
        assertNull(next.layer(1)!!.nested!!.layer(2))
        val host = next.layer(5)!!.nested!!
        val moved = host.layer(2)!!
        assertEquals(0, moved.startTime)
        assertEquals(2999, moved.endTime)
        assertEquals("keep", moved.node["custom"])
        val pos = host.place(moved, 0)
        assertEquals(105f, pos.x, 0.001f)
        assertEquals(90f, pos.y, 0.001f)
        val out = TimelineTree(next, expanded).drop(2, 9, false, 4700)
        val restored = out.layer(2)!!
        assertEquals(4000, restored.startTime)
        assertEquals(6999, restored.endTime)
        assertEquals(420f, restored.location[0], 0.001f)
        assertEquals(310f, restored.location[1], 0.001f)
    }

    @Test fun rejectsCyclesAndLockedGroups() {
        assertEquals(scene, tree.drop(1, 3, true, 1800))
        assertEquals(scene, tree.drop(1, 4, false, 1800))
        val locked = scene.update(1) { it.withLock("all") }
        val rows = TimelineTree(locked, expanded)
        assertEquals(locked, rows.drop(2, 5, true, 1800))
        assertEquals(locked, rows.drop(6, 1, true, 1800))
        assertEquals(locked, rows.byId.getValue(2).move(locked, 2300f))
    }

    @Test fun emptyGroupAcceptsChildAndKeepsOriginalIds() {
        val empty = tree.drop(6, 1, true, 1500)
        assertTrue(empty.layer(5)!!.nested!!.layers.isEmpty())
        val next = TimelineTree(empty, expanded).drop(2, 5, true, 1500)
        assertEquals(2L, next.layer(5)!!.nested!!.layers.single().id)
    }

    @Test fun transferAndHorizontalDragShareOneUndoStep() {
        var current = scene
        val history = EditHistory({ current }) { value, _ -> current = value }
        history.edit("drag", tree.byId.getValue(2).move(current, 1900f))
        history.edit("drag", TimelineTree(current, expanded).drop(2, 6, false, 1800))
        history.endGesture()
        assertEquals(listOf(6L, 2L), current.layer(5)!!.nested!!.layers.map { it.id })
        val after = current
        history.undo()
        assertEquals(scene, current)
        history.redo()
        assertEquals(after, current)
    }

    @Test fun trimInsideHeldPortionKeepsSiblingVisible() {
        val held = Scene.parse("""<scene fps="60" totalTime="6999">
            <embedScene id="1" startTime="1000" endTime="4999">
                <scene fps="60" totalTime="1999" retime="freeze">
                    <shape id="2" startTime="0" endTime="1999"/>
                    <shape id="3" startTime="0" endTime="1999"/>
                </scene>
            </embedScene>
        </scene>""")
        val row = TimelineTree(held, expanded).byId.getValue(2)
        assertEquals(4999, row.layer.endTime)
        val trimmed = row.trim(held, held, false, 4000f)
        val displayed = TimelineTree(trimmed, expanded)
        assertEquals(3999, displayed.byId.getValue(2).layer.endTime)
        assertEquals(4999, displayed.byId.getValue(3).layer.endTime)
        assertEquals(1999, held.layer(1)!!.nested!!.totalTime)
    }

    @Test fun linkedLayersCannotBeSeparated() {
        val linked = scene.update(9) { it.copy(node = it.node.with("parent", "1")) }
        val rows = TimelineTree(linked, expanded)
        assertEquals(linked, rows.drop(9, 5, true, 1800))
        assertEquals(linked, rows.drop(1, 5, true, 1800))
    }

    @Test fun animatedFoldKeepsTheHeaderFixedAndHitRowsAligned() {
        val fold = FoldRows(3, 5, 30f)
        for (progress in listOf(0f, 0.25f, 0.5f, 0.75f, 1f, 0.5f, 0f)) {
            val boundary = 90f + progress * 60f
            assertEquals(0f, fold.offset(2, progress), 0.001f)
            assertEquals(2, fold.index(89f, progress))
            assertEquals(5, fold.index(boundary, progress))
            assertEquals(boundary, 150f - fold.offset(5, progress), 0.001f)
            assertEquals(progress * 60f, fold.height(3, progress) + fold.height(4, progress), 0.001f)
        }
        assertEquals(3, fold.index(104f, 0.25f))
        assertEquals(4, fold.index(134f, 0.75f))
    }

    @Test fun expansionIsViewOnlyAndEditsRoundTripAsOrdinaryGroupLayers() {
        val before = scene.node.toXml()
        val row = TimelineTree(scene, expanded).byId.getValue(2)
        assertEquals(before, scene.node.toXml())
        val moved = row.move(scene, 1800f)
        val reloaded = Scene.parse(moved.toXml())
        val layer = reloaded.focused(row.path)!!.layer(2)!!
        assertEquals(800, layer.startTime)
        assertEquals("keep", layer.node["custom"])
        assertEquals(scene.node.attrs.keys, reloaded.node.attrs.keys - "modifiedTime")
        assertEquals(row.source.node.attrs.keys, layer.node.attrs.keys)
    }

    @Test fun inlineSelectionMapsParentTimeWithoutNavigating() {
        val paths = scene.selectionPaths(setOf(2L, 4L, 9L))
        assertEquals(emptyList<Long>(), paths[9L])
        assertEquals(listOf(1L, 3L), paths[4L])
        val path = paths.getValue(2L)
        assertEquals(15, scene.childFrame(path, 1500))
        assertEquals(90, scene.hostFrame(path, 500))
    }

    @Test fun mixedRemovalEditsEachOwnerOnceAndKeepsOtherChildren() {
        val paths = scene.selectionPaths(setOf(4L, 6L, 9L))
        val changed = scene.deleteAcrossGroups(paths, 1800)
        assertTrue(changed.selectionPaths(paths.keys).isEmpty())
        assertEquals("keep", changed.focused(listOf(1L))!!.layer(2)!!.node["custom"])
        assertEquals(3, scene.selectionPaths(paths.keys).size)
    }

    @Test fun deletingAParentAndItsChildDoesNotRecreateTheGroup() {
        val changed = scene.deleteAcrossGroups(scene.selectionPaths(setOf(1L, 4L, 6L)), 1800)
        assertNull(changed.layer(1))
        assertTrue(changed.layer(5)!!.nested!!.layers.isEmpty())
    }
}
