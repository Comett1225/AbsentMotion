package app.absentmotion

import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class BackupRulesTest {
    private fun externalExcludes(file: String, section: String): Set<String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(file)).documentElement
        val part = if (root.tagName == section) root else root.getElementsByTagName(section).item(0) as Element
        val excludes = part.getElementsByTagName("exclude")
        return (0 until excludes.length).map { excludes.item(it) as Element }.filter { it.getAttribute("domain") == "external" }.map { it.getAttribute("path") }.toSet()
    }

    @Test fun cloudBackupLeavesOutEveryLargeExternalFolderSoTheQuotaIsNeverExceeded() {
        val large = setOf("ai", "compress", "export-staged")
        assertTrue(externalExcludes("src/main/res/xml/data_extraction_rules.xml", "cloud-backup").containsAll(large))
        assertTrue(externalExcludes("src/compat/res/xml/backup_rules.xml", "full-backup-content").containsAll(large))
    }

    @Test fun aDeviceTransferDoesNotCopyTheStagedExport() {
        assertTrue(externalExcludes("src/main/res/xml/data_extraction_rules.xml", "device-transfer").containsAll(setOf("compress", "export-staged")))
    }
}
