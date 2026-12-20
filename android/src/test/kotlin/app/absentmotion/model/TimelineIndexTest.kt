package app.absentmotion.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineIndexTest {
    private fun layer(id: Long, start: Int, end: Int, parent: Long? = null, hidden: Boolean = false): Layer {
        val attrs = linkedMapOf("id" to id.toString(), "startTime" to start.toString(), "endTime" to end.toString())
        if (parent != null) attrs["parent"] = parent.toString()
        if (hidden) attrs["hidden"] = "true"
        return Layer(XmlNode("shape", attrs))
    }

    @Test fun returnsOnlyActiveLayersAtTimestamp() {
        val index = TimelineIndex(listOf(
            layer(1, 0, 1000),
            layer(2, 500, 1500),
            layer(3, 2000, 3000),
        ))
        assertEquals(listOf(1L), index.activeAt(200).map { it.id })
        assertEquals(listOf(1L, 2L), index.activeAt(750).map { it.id })
        assertTrue(index.activeAt(1800).isEmpty())
        assertEquals(listOf(3L), index.activeAt(2500).map { it.id })
    }

    @Test fun skipsHiddenParentsAndHandlesCyclesSafely() {
        val index = TimelineIndex(listOf(
            layer(1, 0, 5000, hidden = true),
            layer(2, 0, 5000, parent = 1),
            layer(3, 0, 5000, parent = 4),
            layer(4, 0, 5000, parent = 3),
        ))
        val active = index.activeAt(1000).map { it.id }
        assertEquals(listOf(3L, 4L), active)
    }
}
