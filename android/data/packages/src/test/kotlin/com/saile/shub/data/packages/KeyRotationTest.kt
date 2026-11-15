package com.saile.shub.data.packages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

/** Troca de chave de assinatura: o app aceita mais de uma chave pública (docs/RUNBOOKS.md). */
class KeyRotationTest {
    private fun pair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
    private fun pub(k: KeyPair) = Base64.getEncoder().encodeToString(k.public.encoded)
    private fun sign(k: KeyPair, raw: ByteArray) = Base64.getEncoder().encodeToString(
        Signature.getInstance("SHA256withECDSA").run { initSign(k.private); update(raw); sign() })

    @Test fun `manifest signed by the old or the new key is accepted while both are embedded`() {
        val old = pair()
        val new = pair()
        val other = pair()
        val raw = "manifesto".toByteArray()
        val v = ManifestVerifier("${pub(old)}\n${pub(new)}\n")
        assertEquals(2, v.keyCount)
        assertTrue(v.verify(raw, sign(old, raw)))
        assertTrue(v.verify(raw, sign(new, raw)))
        assertFalse(v.verify(raw, sign(other, raw)))
        assertFalse(v.verify("outro".toByteArray(), sign(new, raw)))
        assertFalse(v.verify(raw, "não é base64!"))
        // formato do BuildConfig: separadas por vírgula
        assertTrue(ManifestVerifier("${pub(old)},${pub(new)}").verify(raw, sign(new, raw)))
    }

    @Test fun `no key at all is a build error, not a verifier that accepts nothing silently`() {
        assertTrue(runCatching { ManifestVerifier("  \n ") }.isFailure)
    }
}
