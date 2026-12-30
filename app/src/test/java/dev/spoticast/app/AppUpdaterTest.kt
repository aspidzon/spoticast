package dev.spoticast.app

import dev.spoticast.app.runtime.SoloistAbi
import dev.spoticast.app.updater.ReleaseAsset
import dev.spoticast.app.updater.VersionComparator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun comparesSemverAndPrereleaseTags() {
        assertTrue(VersionComparator.isNewer("v0.2.1-alpha", "0.2.0-alpha"))
        assertTrue(VersionComparator.isNewer("v0.2.1", "0.2.1-alpha"))
        assertTrue(VersionComparator.isNewer("v0.3.0-alpha", "0.2.9"))
        assertTrue(VersionComparator.isNewer("v1.0.0", "0.9.9-beta"))
        assertTrue(VersionComparator.isNewer("v0.2.1-beta", "0.2.1-alpha"))
        assertTrue(VersionComparator.isNewer("v0.2.1-alpha.2", "0.2.1-alpha.1"))

        assertFalse(VersionComparator.isNewer("v0.2.1-alpha", "0.2.1-alpha"))
        assertFalse(VersionComparator.isNewer("v0.2.0-alpha", "0.2.1-alpha"))
        assertFalse(VersionComparator.isNewer("v0.2.1-alpha", "0.2.1"))
    }

    @Test
    fun comparesMultiSegmentHotfixVersions() {
        assertTrue(VersionComparator.isNewer("v1.2.5", "1.2.4.2"))
        assertTrue(VersionComparator.isNewer("v1.2.4.2", "1.2.4"))
        assertTrue(VersionComparator.isNewer("v1.2.4.2", "1.2.4.1"))
        assertTrue(VersionComparator.isNewer("v1.2.4.10", "1.2.4.2"))
        assertTrue(VersionComparator.isNewer("v1.2.4.2", "1.2.4.2-alpha"))
        assertTrue(VersionComparator.isNewer("v1.3", "1.2.4.2"))
        assertTrue(VersionComparator.isNewer("v1.2.5+24", "1.2.4.2+23"))

        assertFalse(VersionComparator.isNewer("v1.2.4.2", "1.2.4.2"))
        assertFalse(VersionComparator.isNewer("v1.2.4", "1.2.4.2"))
        assertFalse(VersionComparator.isNewer("v1.2.4.2", "1.2.5"))
        assertFalse(VersionComparator.isNewer("v1.2.4.0", "1.2.4"))
    }

    @Test
    fun selectsBestApkAssetForAbi() {
        val assets = listOf(
            ReleaseAsset("Spoticast-armeabi-v7a-release.apk", "https://example/arm32.apk", 10),
            ReleaseAsset("Spoticast-arm64-v8a-release.apk", "https://example/arm64.apk", 20),
            ReleaseAsset("Spoticast-universal-release.apk", "https://example/univ.apk", 30),
        )
        assertEquals(
            "Spoticast-arm64-v8a-release.apk",
            VersionComparator.selectApkAsset(assets, SoloistAbi.ARM64)?.name,
        )
        assertEquals(
            "Spoticast-armeabi-v7a-release.apk",
            VersionComparator.selectApkAsset(assets, SoloistAbi.ARM32)?.name,
        )

        val universalOnly = listOf(ReleaseAsset("Spoticast-universal-release.apk", "https://example/univ.apk", 30))
        assertEquals(
            "Spoticast-universal-release.apk",
            VersionComparator.selectApkAsset(universalOnly, SoloistAbi.ARM64)?.name,
        )
    }
}
