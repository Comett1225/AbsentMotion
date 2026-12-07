package app.absentmotion.ui.export

import app.absentmotion.export.ExportSettings
import app.absentmotion.model.Scene
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SizeSampleBudgetTest {
    private val scene = Scene.parse("""<scene width="1080" height="1080" fps="60" totalTime="13483"><shape id="1" startTime="0" endTime="13483" s=".rect"/></scene>""")
    private val settings = ExportSettings(720, 60)

    @Test fun lightProjectsAreSampledAndHeavyOnesUseTheModel() {
        assertFalse(tooSlowToSample(5.0, scene, settings))
        assertTrue(tooSlowToSample(150.0, scene, settings))
        assertFalse(tooSlowToSample(Double.NaN, scene, settings))
    }
}
