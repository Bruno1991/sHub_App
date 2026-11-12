package com.saile.shub.data.device

import android.content.Context
import java.security.KeyStore

/**
 * Limpeza do que a ativação por convite (até o 2.1.0) deixou no aparelho: a chave EC `shub_device_v2` no Android
 * Keystore e as preferências `shub_device` (ID e nota do aparelho). Desde o 2.2.0 nada disso é usado.
 * Idempotente e barato: roda a cada abertura, fora da thread principal.
 */
object LegacyIdentity {
    private const val PREFS = "shub_device"
    private const val KEY_ALIAS = "shub_device_v2"

    fun cleanup(context: Context) {
        runCatching { context.applicationContext.deleteSharedPreferences(PREFS) }
        runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
        }
    }
}
