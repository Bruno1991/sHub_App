package com.saile.shub.feature.sync

import com.saile.shub.data.device.HttpStatusException
import com.saile.shub.data.device.NoWifiException
import com.saile.shub.data.packages.LinkGoneException
import com.saile.shub.data.packages.NoSpaceException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class UserMessagesTest {
    private val english = Regex("(?i)\b(failed|error|exception|timeout|space left|ENOSPC)\b")

    @Test
    fun `every error becomes portuguese with an action`() {
        val cases = listOf(
            NoSpaceException(needed = 3_000_000_000, free = 1_000_000_000),
            NoWifiException(),
            LinkGoneException(404),
            HttpStatusException(503, "Service Unavailable"),
            SocketTimeoutException("Read timed out"),
            UnknownHostException("shub.workers.dev"),
            IOException("write failed: ENOSPC (No space left on device)"),
            IllegalStateException("boom"),
        )
        for (e in cases) {
            val m = UserMessages.of(e)
            assertFalse("inglês vazou: $m", english.containsMatchIn(m))
            assertTrue(m.endsWith("."))
        }
        assertTrue(UserMessages.of(NoSpaceException(3_000_000_000, 1_000_000_000)).contains("faltam"))
        assertTrue(UserMessages.of(IOException("write failed: ENOSPC (No space left on device)")).startsWith("Sem espaço"))
        assertTrue(UserMessages.of(HttpStatusException(503, "x")).contains("servidor"))
    }
}
