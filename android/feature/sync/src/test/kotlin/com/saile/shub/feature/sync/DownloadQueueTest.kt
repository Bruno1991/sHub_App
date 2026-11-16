package com.saile.shub.feature.sync

import com.saile.shub.data.device.NetKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/** Fila de downloads (2.7.0: separada do SyncManager, testada na JVM sem Android). */
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadQueueTest {
    private val gate = Any()

    /** Fila com downloads que só terminam quando o teste manda ([release]). */
    private inner class Harness(scope: TestScope, net: NetKind = NetKind.WIFI) {
        val state = MutableStateFlow(SyncState(net = net))
        val started = mutableListOf<String>()
        val gates = ConcurrentHashMap<String, CompletableDeferred<DownloadOutcome>>()
        var userEnqueues = 0
        var empties = 0
        val queue = DownloadQueue(
            state, scope, gate,
            run = { item ->
                started += item.target.key
                gates.getOrPut(item.target.key) { CompletableDeferred() }.await()
            },
            onUserEnqueue = { userEnqueues++ },
            onEmpty = { empties++ },
        )

        fun release(key: String, outcome: DownloadOutcome = DownloadOutcome(key, "ok $key")) =
            gates.getOrPut(key) { CompletableDeferred() }.complete(outcome)
    }

    private fun area(id: String, bytes: Long = 10) = DownloadTarget.Area("RO", id, id, bytes)

    @Test fun `at most three downloads at a time, the rest waits in order`() = runTest(StandardTestDispatcher()) {
        val h = Harness(this)
        h.queue.request(listOf("a", "b", "c", "d", "e").map { area(it) })
        advanceUntilIdle()
        assertEquals(listOf("area:ro:a", "area:ro:b", "area:ro:c"), h.started)
        assertEquals(5, h.state.value.downloads.size)
        assertEquals(3, h.state.value.downloads.count { it.running })
        assertEquals(1, h.userEnqueues)
        h.release("area:ro:b")
        advanceUntilIdle()
        assertEquals("o próximo da fila começa", "area:ro:d", h.started.last())
        listOf("area:ro:a", "area:ro:c", "area:ro:d", "area:ro:e").forEach { h.release(it) }
        advanceUntilIdle()
        assertTrue(h.state.value.downloads.isEmpty())
        assertEquals(1, h.empties)
        assertTrue(h.state.value.message!!.startsWith("Concluído:"))
    }

    @Test fun `the same package never enters twice`() = runTest(StandardTestDispatcher()) {
        val h = Harness(this)
        h.queue.request(listOf(area("a"), area("a")))
        h.queue.request(listOf(area("a")))
        advanceUntilIdle()
        assertEquals(1, h.state.value.downloads.size)
        assertEquals(listOf("area:ro:a"), h.started)
        h.release("area:ro:a")
        advanceUntilIdle()
    }

    @Test fun `cancelling a queued package removes it without starting it`() = runTest(StandardTestDispatcher()) {
        val h = Harness(this)
        h.queue.request(listOf("a", "b", "c", "d").map { area(it) })
        advanceUntilIdle()
        h.queue.cancel("area:ro:d")
        advanceUntilIdle()
        assertFalse(h.state.value.downloads.any { it.key == "area:ro:d" })
        assertFalse("area:ro:d" in h.started)
        h.queue.cancelAll()
        advanceUntilIdle()
        assertTrue(h.state.value.downloads.isEmpty())
        assertTrue(h.state.value.message!!.startsWith("Interrompido"))
    }

    @Test fun `an exclusive job holds the queue until it ends`() = runTest(StandardTestDispatcher()) {
        val h = Harness(this)
        h.state.value = h.state.value.copy(busy = true)
        h.queue.request(listOf(area("a")))
        advanceUntilIdle()
        assertTrue("nada começa com verificação ou remoção em andamento", h.started.isEmpty())
        h.state.value = h.state.value.copy(busy = false)
        h.queue.pump()
        advanceUntilIdle()
        assertEquals(listOf("area:ro:a"), h.started)
        h.release("area:ro:a")
        advanceUntilIdle()
    }

    @Test fun `over 1 GB on mobile data waits for the user, and no means nothing is queued`() = runTest(StandardTestDispatcher()) {
        val h = Harness(this, net = NetKind.MOBILE)
        val big = area("grande", MobileData.LIMIT_BYTES + 1)
        h.queue.request(listOf(big))
        assertNotNull(h.state.value.confirm)
        assertTrue(h.state.value.downloads.isEmpty())
        assertEquals(listOf(big), h.queue.dismissConfirm())
        assertNull(h.state.value.confirm)
        h.queue.request(listOf(big))
        h.queue.confirmMobile()
        advanceUntilIdle()
        assertEquals(listOf("area:ro:grande"), h.started)
        h.release("area:ro:grande")
        advanceUntilIdle()
    }

    @Test fun `automatic update never starts the foreground service nor touches the user message`() = runTest(StandardTestDispatcher()) {
        val h = Harness(this)
        h.state.value = h.state.value.copy(message = "anterior")
        val items = h.queue.enqueue(listOf(area("a")), auto = true)
        advanceUntilIdle()
        assertEquals(0, h.userEnqueues)
        assertTrue(items.single().auto)
        h.release("area:ro:a")
        advanceUntilIdle()
        assertEquals("anterior", h.state.value.message)
    }

    @Test fun `cancelling a queued package reports a cancelled outcome to whoever started it`() = runTest(StandardTestDispatcher()) {
        val state = MutableStateFlow(SyncState(net = NetKind.WIFI))
        val done = mutableListOf<Pair<String, DownloadOutcome>>()
        val gates = ConcurrentHashMap<String, CompletableDeferred<DownloadOutcome>>()
        val queue = DownloadQueue(state, this, gate, run = { gates.getOrPut(it.target.key) { CompletableDeferred() }.await() },
            onItemDone = { item, outcome -> done += item.target.key to outcome }, maxParallel = 1)
        queue.request(listOf(area("a"), DownloadTarget.Region("RO", "Satélite de Rondônia", 10, satellite = true)))
        advanceUntilIdle()
        queue.cancel("regiao:ro")   // ainda na fila: nunca começou
        advanceUntilIdle()
        val (key, outcome) = done.single()
        assertEquals("regiao:ro", key)
        assertTrue("o SyncManager desfaz o pedido do satélite com isto", outcome.cancelled)
        gates.getOrPut("area:ro:a") { CompletableDeferred() }.complete(DownloadOutcome("a", "ok"))
        advanceUntilIdle()
    }
}
