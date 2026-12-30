package app.fiberdeck.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OtaWidgetTest {

    @Test
    fun versionParsingAndCompare() {
        assertEquals(listOf(1, 2, 3), OtaLogic.parseVersion("v1.2.3"))
        assertEquals(listOf(1, 0), OtaLogic.parseVersion("1.0"))
        assertEquals(listOf(2, 0, 0), OtaLogic.parseVersion("v2.0.0-beta"))
        assertNull(OtaLogic.parseVersion("latest"))
        assertNull(OtaLogic.parseVersion("1.x.0"))
        assertNull(OtaLogic.parseVersion(null))

        assertTrue(OtaLogic.isUpdateAvailable("1.0.0", "1.0.1"))
        assertTrue(OtaLogic.isUpdateAvailable("1.9.9", "2.0.0"))
        assertFalse(OtaLogic.isUpdateAvailable("1.0.0", "1.0.0"))
        assertFalse(OtaLogic.isUpdateAvailable("1.0.1", "1.0.0"))
        assertFalse(OtaLogic.isUpdateAvailable("1.0", "1.0.0"))
        assertFalse(OtaLogic.isUpdateAvailable("1.0.0", "not-a-version"))
    }

    @Test
    fun releaseJsonParsing() {
        val json = """
            {
              "tag_name": "v1.1.0",
              "name": "FiberDeck 1.1.0",
              "body": "Line one\nLine two",
              "assets": [
                {
                  "name": "FiberDeck-v1.1.0.apk",
                  "size": 1500000,
                  "browser_download_url": "https://github.com/Zorin16/FiberDeck/releases/download/v1.1.0/FiberDeck-v1.1.0.apk"
                },
                {
                  "name": "checksums.txt",
                  "size": 100,
                  "browser_download_url": "https://example.invalid/checksums.txt"
                }
              ]
            }
        """.trimIndent()
        val release = OtaLogic.parseReleaseJson(json)!!
        assertEquals("v1.1.0", release.tag)
        assertEquals("1.1.0", release.version)
        assertEquals(
            "https://github.com/Zorin16/FiberDeck/releases/download/" +
                "v1.1.0/FiberDeck-v1.1.0.apk",
            release.apkUrl,
        )
        assertEquals(1_500_000L, release.apkSizeBytes)
        assertEquals("Line one\nLine two", release.notes)
    }

    @Test
    fun releaseJsonWithoutMatchingAsset() {
        val json = """{"tag_name":"v1.1.0","body":"","assets":[
            {"name":"other.apk","size":10,
             "browser_download_url":"https://example.invalid/other.apk"}]}"""
        val release = OtaLogic.parseReleaseJson(json)!!
        assertNull(release.apkUrl)
        assertNull(OtaLogic.parseReleaseJson("{}"))
        assertNull(OtaLogic.parseReleaseJson("not json"))
    }

    @Test
    fun redirectTagParsing() {
        assertEquals(
            "v1.2.0",
            OtaLogic.tagFromRedirect(
                "https://github.com/Zorin16/FiberDeck/releases/tag/v1.2.0",
            ),
        )
        assertNull(
            OtaLogic.tagFromRedirect(
                "https://github.com/Zorin16/FiberDeck/releases",
            ),
        )
        assertNull(OtaLogic.tagFromRedirect(null))
        assertEquals(
            "https://github.com/Zorin16/FiberDeck/releases/download/" +
                "v1.2.0/FiberDeck-v1.2.0.apk",
            OtaConfig.assetDownloadUrl("v1.2.0"),
        )
    }

    @Test
    fun widgetSnapshotCodec() {
        val snapshot = WidgetSnapshot(
            internetConnected = true,
            devicesOnline = 7,
            rxPowerDbm = -21.5,
            host = "192.168.100.1",
            updatedAtMillis = 1_700_000_000_000L,
        )
        assertEquals(
            snapshot,
            WidgetSnapshotLogic.decode(WidgetSnapshotLogic.encode(snapshot)),
        )
        val unknown = WidgetSnapshot(null, null, null, null, 42L)
        assertEquals(
            unknown,
            WidgetSnapshotLogic.decode(WidgetSnapshotLogic.encode(unknown)),
        )
        assertNull(WidgetSnapshotLogic.decode(null))
        assertNull(WidgetSnapshotLogic.decode("garbage"))

        assertFalse(snapshot.isStale(snapshot.updatedAtMillis + 60_000))
        assertTrue(
            snapshot.isStale(
                snapshot.updatedAtMillis +
                    WidgetSnapshot.STALE_AFTER_MILLIS + 1,
            ),
        )
        assertTrue(
            WidgetSnapshotLogic.updatedLabel(null, 0)
                .contains("Open FiberDeck"),
        )
        assertTrue(
            WidgetSnapshotLogic.updatedLabel(
                snapshot,
                snapshot.updatedAtMillis +
                    WidgetSnapshot.STALE_AFTER_MILLIS + 1,
            ).contains("stale"),
        )
    }
}
