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

    private fun pkg(uf: String, bytes: Long = 10) = DownloadTarget.Region(uf, "Dados de $uf", bytes)

    @Test fun `at most three downloads at a time, the rest waits in order`() = runTest(StandardTestDispatcher()) {
        val h = Harness(this)
        h.queue.request(listOf("a", "b", "c", "d", "e").map { pkg(it) })
        advanceUntilIdle()
        assertEquals(listOf("regiao:a", "regiao:b", "regiao:c"), h.started)
        assertEquals(5, h.state.value.downloads.size)
        assertEquals(3, h.state.value.downloads.count { it.running })
        assertEquals(1, h.userEnqueues)
        h.release("regiao:b")
        advanceUntilIdle()
        assertEquals("o próximo da fila começa", "regiao:d", h.started.last())
        listOf("regiao:a", "regiao:c", "regiao:d", "regiao:e").forEach { h.release(it) }
        advanceUntilIdle()
        assertTrue(h.state.value.downloads.isEmpty())
        assertEquals(1, h.empties)
        assertTrue(h.state.value.message!!.startsWith("Concluído:"))
    }

    @Test fun `the same package never enters twice`() = runTest(StandardTestDispatcher()) {
        val h = Harness(this)
        h.queue.request(listOf(pkg("a"), pkg("a")))
        h.queue.request(listOf(pkg("a")))
        advanceUntilIdle()
        assertEquals(1, h.state.value.downloads.size)
        assertEquals(listOf("regiao:a"), h.started)
        h.release("regiao:a")
        advanceUntilIdle()
    }

    @Test fun `cancelling a queued package removes it without starting it`() = runTest(StandardTestDispatcher()) {
        val h = Harness(this)
        h.queue.request(listOf("a", "b", "c", "d").map { pkg(it) })
        advanceUntilIdle()
        h.queue.cancel("regiao:d")
        advanceUntilIdle()
        assertFalse(h.state.value.downloads.any { it.key == "regiao:d" })
        assertFalse("regiao:d" in h.started)
        h.queue.cancelAll()
        advanceUntilIdle()
        assertTrue(h.state.value.downloads.isEmpty())
        assertTrue(h.state.value.message!!.startsWith("Interrompido"))
    }

    @Test fun `an exclusive job holds the queue until it ends`() = runTest(StandardTestDispatcher()) {
        val h = Harness(this)
        h.state.value = h.state.value.copy(busy = true)
        h.queue.request(listOf(pkg("a")))
        advanceUntilIdle()
        assertTrue("nada começa com verificação ou remoção em andamento", h.started.isEmpty())
        h.state.value = h.state.value.copy(busy = false)
        h.queue.pump()
        advanceUntilIdle()
        assertEquals(listOf("regiao:a"), h.started)
        h.release("regiao:a")
        advanceUntilIdle()
    }

    @Test fun `over 1 GB on mobile data waits for the user, and no means nothing is queued`() = runTest(StandardTestDispatcher()) {
        val h = Harness(this, net = NetKind.MOBILE)
        val big = pkg("grande", MobileData.LIMIT_BYTES + 1)
        h.queue.request(listOf(big))
        assertNotNull(h.state.value.confirm)
        assertTrue(h.state.value.downloads.isEmpty())
        assertEquals(listOf(big), h.queue.dismissConfirm())
        assertNull(h.state.value.confirm)
        h.queue.request(listOf(big))
        h.queue.confirmMobile()
        advanceUntilIdle()
        assertEquals(listOf("regiao:grande"), h.started)
        h.release("regiao:grande")
        advanceUntilIdle()
    }

    @Test fun `automatic update never starts the foreground service nor touches the user message`() = runTest(StandardTestDispatcher()) {
        val h = Harness(this)
        h.state.value = h.state.value.copy(message = "anterior")
        val items = h.queue.enqueue(listOf(pkg("a")), auto = true)
        advanceUntilIdle()
        assertEquals(0, h.userEnqueues)
        assertTrue(items.single().auto)
        h.release("regiao:a")
        advanceUntilIdle()
        assertEquals("anterior", h.state.value.message)
    }

    @Test fun `cancelling a queued package reports a cancelled outcome to whoever started it`() = runTest(StandardTestDispatcher()) {
        val state = MutableStateFlow(SyncState(net = NetKind.WIFI))
        val done = mutableListOf<Pair<String, DownloadOutcome>>()
        val gates = ConcurrentHashMap<String, CompletableDeferred<DownloadOutcome>>()
        val queue = DownloadQueue(state, this, gate, run = { gates.getOrPut(it.target.key) { CompletableDeferred() }.await() },
            onItemDone = { item, outcome -> done += item.target.key to outcome }, maxParallel = 1)
        queue.request(listOf(pkg("a"), pkg("ro")))
        advanceUntilIdle()
        queue.cancel("regiao:ro")   // ainda na fila: nunca começou
        advanceUntilIdle()
        val (key, outcome) = done.single()
        assertEquals("regiao:ro", key)
        assertTrue("o SyncManager esquece o /regions/<uf> guardado com isto", outcome.cancelled)
        gates.getOrPut("regiao:a") { CompletableDeferred() }.complete(DownloadOutcome("a", "ok"))
        advanceUntilIdle()
    }

    @Test fun `finish clears downloads and working before done await resumes`() = runTest(StandardTestDispatcher()) {
        val state = MutableStateFlow(SyncState(net = NetKind.WIFI))
        val gateItem = CompletableDeferred<DownloadOutcome>()
        var workingInOnItemDone: Boolean? = null
        val queue = DownloadQueue(
            state, this, gate,
            run = { gateItem.await() },
            onItemDone = { _, _ -> workingInOnItemDone = state.value.working },
        )
        val item = queue.enqueue(listOf(pkg("ro")), auto = true).single()
        advanceUntilIdle()
        assertTrue(state.value.working)
        assertEquals(1, state.value.downloads.size)
        gateItem.complete(DownloadOutcome("ro", "ok"))
        val outcome = item.done.await()
        assertEquals("ok", outcome.message)
        assertFalse("working deve estar false antes de done.await() acordar", state.value.working)
        assertTrue("downloads deve estar vazio antes de done.await() acordar", state.value.downloads.isEmpty())
        assertEquals(false, workingInOnItemDone)
    }

    @Test fun `confirmMobile clears confirm and enqueues atomically before notifying onUserEnqueue`() = runTest(StandardTestDispatcher()) {
        val state = MutableStateFlow(SyncState(net = NetKind.MOBILE))
        val gateItem = CompletableDeferred<DownloadOutcome>()
        var confirmDuringCallback: MobileConfirm? = MobileConfirm(99, 99)
        var downloadsDuringCallback = -1
        var userEnqueues = 0
        val queue = DownloadQueue(
            state, this, gate,
            run = { gateItem.await() },
            onUserEnqueue = {
                userEnqueues++
                confirmDuringCallback = state.value.confirm
                downloadsDuringCallback = state.value.downloads.size
            },
        )
        queue.request(listOf(pkg("grande", MobileData.LIMIT_BYTES + 1)))
        assertNotNull(state.value.confirm)
        queue.confirmMobile()
        queue.confirmMobile() // segunda chamada é no-op
        assertNull(confirmDuringCallback)
        assertEquals(1, downloadsDuringCallback)
        assertEquals(1, userEnqueues)
        advanceUntilIdle()
        gateItem.complete(DownloadOutcome("grande", "ok"))
        advanceUntilIdle()
    }
}
