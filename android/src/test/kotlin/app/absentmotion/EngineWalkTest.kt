package app.absentmotion

import app.absentmotion.model.Scene
import app.absentmotion.model.fontNames
import app.absentmotion.model.imageUris
import app.absentmotion.model.modelUris
import app.absentmotion.model.walkForEngine
import org.junit.Assert.assertEquals
import org.junit.Test

class EngineWalkTest {
    private val scene = Scene.parse("""<scene width="100" height="100" fps="30">
        <media uri="m1" duration="1000"/>
        <text id="1" font="googlefonts:Roboto:400:false"/><text id="2"/>
        <shape id="3" fillType="media" fillImage="img1"/>
        <shape id="4" fillImage="img2"/>
        <shape id="5" fillType="color" fillImage="nope"/>
        <model id="6" src="model.glb" pose="p"/>
        <embedScene id="7"><scene><text id="8" font="f2"/><shape id="9" fillImage="img3"/>
            <effect id="absent.facetrack"><facepath uri="face"/></effect></scene></embedScene>
        </scene>""")

    @Test fun theSingleScanMatchesTheIndividualWalks() {
        val scan = scene.node.walkForEngine()
        assertEquals(scene.fontNames(), scan.fonts)
        assertEquals(scene.node.imageUris(), scan.images)
        assertEquals(scene.node.modelUris(), scan.models)
        assertEquals(scene.media.map { it.uri }, scan.media.map { it.uri })
    }
}
