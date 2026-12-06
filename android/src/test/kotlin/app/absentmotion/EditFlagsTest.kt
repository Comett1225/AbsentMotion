package app.absentmotion

import app.absentmotion.model.EDIT_FLAG_FACE
import app.absentmotion.model.EDIT_FLAG_GROUPS
import app.absentmotion.model.EDIT_FLAG_OUTLINE
import app.absentmotion.model.EDIT_FLAG_STAB
import app.absentmotion.model.XmlNode
import org.junit.Assert.assertEquals
import org.junit.Test

class EditFlagsTest {
    @Test fun aPlainSceneHasNoFlags() {
        val scene = XmlNode.parse("""<scene><shape id="1"/><text id="2"/></scene>""")
        assertEquals(0, scene.editFlags())
    }

    @Test fun groupsOutlinesFacesAndStabilizersSetTheirFlags() {
        val group = XmlNode.parse("""<scene><embedScene id="1"><scene><shape id="2"/></scene></embedScene></scene>""")
        assertEquals(EDIT_FLAG_GROUPS, group.editFlags())
        val outline = XmlNode.parse("""<scene><shape id="1" outlineShape="abs"/></scene>""")
        assertEquals(EDIT_FLAG_OUTLINE, outline.editFlags())
        val face = XmlNode.parse("""<scene><effect id="absent.facetrack"><facepath/></effect></scene>""")
        assertEquals(EDIT_FLAG_FACE, face.editFlags())
        val stab = XmlNode.parse("""<scene><effect id="absent.stabilizer"><stabpath/></effect></scene>""")
        assertEquals(EDIT_FLAG_STAB, stab.editFlags())
    }

    @Test fun nestedContentIsSeenThroughCachedChildren() {
        val scene = XmlNode.parse("""<scene><embedScene id="1"><scene><shape id="2" outlineShape="abs"/></scene></embedScene></scene>""")
        assertEquals(EDIT_FLAG_GROUPS or EDIT_FLAG_OUTLINE, scene.editFlags())
        val edited = scene.withChild("extra", XmlNode("shape", mapOf("id" to "9", "outlineShape" to "abs")))
        assertEquals(scene.editFlags(), edited.editFlags())
    }
}
