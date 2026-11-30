package app.absentmotion.pc

import app.absentmotion.desk.DeskOs
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class MsiActionsTest {
    private fun rows(msi: File, sql: String, columns: Int): List<List<String>> {
        val script = "\$ProgressPreference = 'SilentlyContinue'; \$i = New-Object -ComObject WindowsInstaller.Installer; " +
            "\$d = \$i.GetType().InvokeMember('OpenDatabase', 'InvokeMethod', \$null, \$i, @('${msi.absolutePath}', 0)); " +
            "\$v = \$d.GetType().InvokeMember('OpenView', 'InvokeMethod', \$null, \$d, @(\"$sql\")); " +
            "\$v.GetType().InvokeMember('Execute', 'InvokeMethod', \$null, \$v, \$null); " +
            "while (\$r = \$v.GetType().InvokeMember('Fetch', 'InvokeMethod', \$null, \$v, \$null)) { " +
            "((1..$columns) | ForEach-Object { \$r.GetType().InvokeMember('StringData', 'GetProperty', \$null, \$r, \$_) }) -join '|' }"
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
        val process = ProcessBuilder("powershell", "-NoProfile", "-EncodedCommand", encoded).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val text = process.inputStream.bufferedReader().readText()
        assertEquals(text, 0, process.waitFor())
        return text.lines().filter { it.isNotBlank() }.map { it.split('|') }
    }

    @Test fun installingRunsNoCustomActionDll() {
        assumeTrue(DeskOs.windows)
        val msi = File("build/compose/binaries/main/msi").listFiles { f -> f.extension == "msi" }?.maxByOrNull { it.lastModified() }
        assumeTrue("run gradlew packageMsi first", msi != null)
        val dlls = rows(msi!!, "SELECT Action, Type FROM CustomAction", 2).filter { it[1].toInt() and 7 == 1 }.map { it[0] }.toSet()
        val sequenced = rows(msi, "SELECT Action, Condition FROM InstallUISequence", 2) + rows(msi, "SELECT Action, Condition FROM InstallExecuteSequence", 2)
        assertEquals(listOf(listOf("WixRemoveFoldersEx", "REMOVE~=\"ALL\"")), sequenced.filter { it[0] in dlls })
        val clicked = rows(msi, "SELECT Dialog_, Control_, Argument FROM ControlEvent WHERE Event='DoAction'", 3).filter { it[2] in dlls }
        assertEquals(listOf(listOf("LicenseAgreementDlg", "Print", "WixUIPrintEula")), clicked)
        assertEquals(listOf(listOf("1")), rows(msi, "SELECT Value FROM Property WHERE Property='WIXUI_DONTVALIDATEPATH'", 1))
        assertEquals(emptyList<List<String>>(), rows(msi, "SELECT Name FROM Binary WHERE Name='JpCaDll'", 1))
    }
}
