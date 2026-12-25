package app.noctra.feature.sync

import app.noctra.core.SyncReport
import app.noctra.core.SyncResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class DeviceSyncTest {
    private fun broadcast(address: String, prefix: Int) =
        broadcastAddress(InetAddress.getByName(address) as Inet4Address, prefix)

    @Test
    fun `broadcast address covers the whole network`() {
        assertEquals("192.168.43.255", broadcast("192.168.43.17", 24))
        assertEquals("172.20.10.15", broadcast("172.20.10.2", 28))
        assertEquals("10.0.255.255", broadcast("10.0.3.4", 16))
        assertEquals("192.168.1.5", broadcast("192.168.1.5", 32))
    }

    @Test
    fun `a sync is described by what it changed here`() {
        val report = SyncReport("Tablet", seriesAdded = 2u, seriesRemoved = 0u, seriesUpdated = 1u)
        assertEquals("Synced with Tablet: series 2 added, 1 updated", describe(report))
        assertEquals("Synced with Tablet, nothing new here", describe(SyncReport("Tablet", 0u, 0u, 0u)))
        assertEquals("No paired devices", describe(SyncResult(emptyList(), emptyList(), emptyList())))
        assertTrue(describe(SyncResult(emptyList(), listOf("Tablet"), emptyList())).startsWith("Couldn't find Tablet."))
    }

    @Test
    fun `a pairing code fits a QR code that is easy to scan`() {
        val modules = qrModules("noctra-sync:1:0123456789ABCDEF:47653:192.168.100.100,192.168.143.200")
        assertEquals(modules.width, modules.height)
        assertTrue("${modules.width} squares", modules.width in 25..50)
    }
}
