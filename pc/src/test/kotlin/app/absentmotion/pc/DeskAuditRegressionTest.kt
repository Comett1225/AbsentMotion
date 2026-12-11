package app.absentmotion.pc

import app.absentmotion.editor.worldMatrix
import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopNative
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DeskAuditRegressionTest {
    @Test fun kotlinWorldMatrixMatchesCppRendererForParentedLayersWithPivots() {
        val xml = """<scene width="1080" height="1920" fps="30" totalTime="1000">
            <shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect">
                <transform>
                    <location value="200,300,0"/>
                    <pivot value="100,-40"/>
                    <scale value="2,1.5"/>
                    <rotation value="30"/>
                </transform>
            </shape>
            <shape id="2" parent="1" startTime="0" endTime="1000" fillType="color" s=".rect">
                <transform>
                    <location value="40,-20,0"/>
                    <pivot value="50,25"/>
                    <scale value="0.75,1.25"/>
                    <rotation value="-15"/>
                </transform>
            </shape>
        </scene>"""
        val scene = Scene.parse(xml)
        val ktMatrix = scene.worldMatrix(2L, 0)!!
        val handle = DesktopNative.create()
        try {
            assertNull(DesktopNative.setScene(handle, xml))
            val cpp = DesktopNative.layerMatrix(handle, 2L, 0.0)!!
            for (pt in listOf(0f to 0f, 50f to 25f, -30f to 80f)) {
                val mapped = floatArrayOf(pt.first, pt.second)
                ktMatrix.mapPoints(mapped)
                val cx = cpp[0] * pt.first + cpp[1] * pt.second + cpp[2]
                val cy = cpp[3] * pt.first + cpp[4] * pt.second + cpp[5]
                assertEquals(cx, mapped[0], 1e-3f)
                assertEquals(cy, mapped[1], 1e-3f)
            }
        } finally {
            DesktopNative.destroy(handle)
        }
    }

    @Test fun sum120RespectsLoopedSpinRpm() {
        fun spinXml(loop: String?): String {
            val loopAttr = if (loop != null) " loop=\"$loop\"" else ""
            return """<scene width="200" height="200" fps="30" totalTime="10000">
                <shape id="1" startTime="0" endTime="10000" fillType="color" s=".rect">
                    <transform>
                        <location value="100,100,0"/>
                        <scale value="1,1"/>
                        <rotation value="0"/>
                    </transform>
                    <property name="size" type="vec2" value="80,20"/>
                    <fillColor value="#ffff0000"/>
                    <effect id="absent.spin" hidden="false">
                        <property name="style" type="float" value="1"/>
                        <property name="rpm" type="float"$loopAttr>
                            <kf t="0" v="0"/>
                            <kf t="0.2" v="15"/>
                        </property>
                    </effect>
                </shape>
            </scene>"""
        }
        val handle = DesktopNative.create()
        try {
            assertNull(DesktopNative.setScene(handle, spinXml(null)))
            val plain = DesktopNative.layerMatrix(handle, 1L, 8000.0)!!
            assertNull(DesktopNative.setScene(handle, spinXml("repeat")))
            val looped = DesktopNative.layerMatrix(handle, 1L, 8000.0)!!
            assertFalse(plain.contentEquals(looped))
            assertEquals(1f, looped[0], 0.05f)
            assertEquals(0f, plain[0], 0.05f)
        } finally {
            DesktopNative.destroy(handle)
        }
    }
}
