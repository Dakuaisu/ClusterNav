package com.clusternav.android.persistence

import android.app.Application
import android.content.res.XmlResourceParser
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.R
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupRulesTests {

    private fun parseExcludes(xmlResId: Int): Map<String, Set<String>> {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val parser: XmlResourceParser = ctx.resources.getXml(xmlResId)
        val sections = mutableMapOf<String, MutableSet<String>>()
        var currentSection = "root"
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "full-backup-content", "cloud-backup", "device-transfer" -> {
                        currentSection = parser.name
                        if (currentSection !in sections) sections[currentSection] = mutableSetOf()
                    }
                    "exclude" -> {
                        val domain = parser.getAttributeValue(null, "domain")
                        val path = parser.getAttributeValue(null, "path")
                        sections.getOrPut(currentSection) { mutableSetOf() }.add("$domain:$path")
                    }
                }
            }
            parser.next()
        }
        return sections
    }

    @Test
    fun backupAndDeviceTransferExcludeRoutesWidgetHondaKeysAndGroupPrefs() {
        val required = setOf(
            "root:no_backup/",
            "file:saved-routes.json",
            "file:routes/",
            "file:Vault/",
            "file:Hazards/",
            "file:crash-emergency.json",
            "file:garage.json",
            "sharedpref:${com.clusternav.android.ble.HondaKeyStore.PREFS_NAME}.xml",
            "sharedpref:${com.clusternav.android.widgets.WidgetSnapshotStore.PREFS_NAME}.xml",
            "sharedpref:${com.clusternav.android.group.GroupRideController.PREFS_NAME}.xml",
            "sharedpref:${com.clusternav.android.garage.ReminderWorker.PREFS_NAME}.xml"
        )
        val legacy = parseExcludes(R.xml.backup_rules).getValue("full-backup-content")
        for (entry in required) {
            assertTrue("backup_rules.xml missing exclude $entry (has $legacy)", entry in legacy)
        }

        val extraction = parseExcludes(R.xml.data_extraction_rules)
        val cloud = extraction.getValue("cloud-backup")
        val transfer = extraction.getValue("device-transfer")
        for (entry in required) {
            assertTrue("data_extraction_rules.xml <cloud-backup> missing $entry (has $cloud)", entry in cloud)
            assertTrue("data_extraction_rules.xml <device-transfer> missing $entry (has $transfer)", entry in transfer)
        }
    }
}
