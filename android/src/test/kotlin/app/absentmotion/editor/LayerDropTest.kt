package app.absentmotion.editor

import app.absentmotion.model.Scene
import app.absentmotion.shapeLayer
import org.junit.Assert.assertEquals
import org.junit.Test

class LayerDropTest {
    private val scene = (1L..4L).fold(Scene.create("p", 100, 100, 30, 0)) { s, id -> s.add(shapeLayer("shape", id = id)) }

    @Test fun droppedLayersLandOnTheRowUnderTheCursorInTheirOwnOrder() {
        val added = scene.add(shapeLayer("shape", id = 9)).add(shapeLayer("shape", id = 8))
        assertEquals(listOf(1L, 9L, 8L, 2L, 3L, 4L), added.landed(listOf(9L, 8L), 1).layers.map { it.id })
        assertEquals(listOf(9L, 8L, 1L, 2L, 3L, 4L), added.landed(listOf(9L, 8L), 0).layers.map { it.id })
        assertEquals(listOf(1L, 2L, 3L, 4L, 9L, 8L), added.landed(listOf(9L, 8L), 99).layers.map { it.id })
        assertEquals(added, added.landed(listOf(77L), 1))
    }
}
