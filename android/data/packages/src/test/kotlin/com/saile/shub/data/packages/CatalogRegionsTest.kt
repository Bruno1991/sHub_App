package com.saile.shub.data.packages

import com.saile.shub.data.device.NoWifiException
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

/** Uma região com dados ruins é ignorada sozinha; rede e cancelamento nunca são engolidos. */
class CatalogRegionsTest {

    @Test
    fun `invalid region is skipped when another one is valid`() {
        val out = keepValidRegions(listOf("ro", "mt")) { if (it == "ro") throw ManifestRejectedException() else it }
        assertEquals(listOf("mt"), out)
    }

    @Test
    fun `all regions rejected rethrows the first error so the user sees it`() {
        assertThrows(ManifestRejectedException::class.java) {
            keepValidRegions(listOf("ro")) { throw ManifestRejectedException() }
        }
        assertThrows(JSONException::class.java) {
            keepValidRegions(listOf("ro", "mt")) { throw JSONException("x") }
        }
    }

    @Test
    fun `network errors and cancellation are never swallowed`() {
        assertThrows(NoWifiException::class.java) {
            keepValidRegions(listOf("ro", "mt")) { if (it == "ro") throw NoWifiException() else it }
        }
        assertThrows(CancellationException::class.java) {
            keepValidRegions(listOf("ro", "mt")) { if (it == "ro") throw CancellationException("cancelado") else it }
        }
    }

    @Test
    fun `empty catalog is just empty`() {
        assertEquals(emptyList<String>(), keepValidRegions(emptyList<String>()) { it })
    }

    @Test
    fun `older remote manifest is never an update`() {
        val new = RegionManifest.parse(testManifest(version = "2026.11.12.1500"))
        val old = RegionManifest.parse(testManifest(version = "2026.11.10.0900"))
        assertTrue(PackageSync.isDowngrade(old, new))
        assertFalse(PackageSync.isDowngrade(new, old))
        assertFalse(PackageSync.isDowngrade(new, null))
        assertFalse(PackageSync.isDowngrade(new, new))
    }
}
