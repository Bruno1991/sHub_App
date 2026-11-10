package com.saile.shub.data.device

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * Identidade do aparelho, sem login.
 * Par EC P-256 no Android Keystore (a chave privada não sai do hardware). O cadastro usa um convite
 * de uso único; depois toda requisição é assinada sobre método, caminho, horário, aparelho e hash do corpo.
 */
class DeviceIdentity(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("shub_device", Context.MODE_PRIVATE)

    val deviceId: String? get() = prefs.getString(KEY_ID, null)
    val isEnrolled: Boolean get() = deviceId != null
    val note: String? get() = prefs.getString(KEY_NOTE, null)

    internal fun saveEnrollment(id: String, note: String) = prefs.edit().putString(KEY_ID, id).putString(KEY_NOTE, note).apply()

    fun forget() {
        prefs.edit().clear().apply()
        runCatching { keyStore().deleteEntry(ALIAS) }
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun privateKey(): PrivateKey {
        (keyStore().getKey(ALIAS, null) as? PrivateKey)?.let { return it }
        val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        gen.initialize(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
        )
        return gen.generateKeyPair().private
    }

    fun publicKeyBase64(): String {
        privateKey()
        return Base64.encodeToString(keyStore().getCertificate(ALIAS).publicKey.encoded, Base64.NO_WRAP)
    }

    fun sign(message: String): String = Signature.getInstance("SHA256withECDSA").run {
        initSign(privateKey())
        update(message.toByteArray(Charsets.UTF_8))
        Base64.encodeToString(sign(), Base64.NO_WRAP)
    }

    fun deviceName(): String = Build.DEVICE
    fun model(): String = Build.MODEL

    companion object {
        private const val ALIAS = "shub_device_v2"
        private const val KEY_ID = "device_id"
        private const val KEY_NOTE = "note"

        fun isValidInvite(code: String?): Boolean = code != null && Regex("^[A-Za-z0-9_-]{16,64}$").matches(code)

        fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        /** Mensagem assinada — idêntica à do Worker (auth.js → canonical). */
        fun canonical(method: String, pathAndQuery: String, timestamp: Long, deviceId: String, body: ByteArray): String =
            "${method.uppercase()}\n$pathAndQuery\n$timestamp\n$deviceId\n${sha256Hex(body)}"
    }
}
