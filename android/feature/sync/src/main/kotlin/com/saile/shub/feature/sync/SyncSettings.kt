package com.saile.shub.feature.sync

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Ajustes de atualização (docs/UPDATES.md §3–4). [testerMode] é ligado tocando 7 vezes na versão em Configurações →
 * Sobre e só então mostra o ajuste [testChannel].
 */
data class SyncSettings(
    val autoUpdate: Boolean = true,
    val onlyCharging: Boolean = true,
    val testerMode: Boolean = false,
    val testChannel: Boolean = false,
) {
    /** Canal das chamadas de catálogo: "teste" só com o modo de testes E o ajuste ligados. */
    val channel: String? get() = if (testerMode && testChannel) "teste" else null
}

/** Persistência dos [SyncSettings] (SharedPreferences), observável. */
class SyncPrefs internal constructor(private val store: Store) {
    /** Onde os ajustes ficam (SharedPreferences no app, memória nos testes). */
    interface Store {
        fun getBoolean(key: String, default: Boolean): Boolean
        fun putBoolean(key: String, value: Boolean)
    }

    constructor(context: Context) : this(
        context.getSharedPreferences("shub_sync_settings", Context.MODE_PRIVATE).let { p ->
            object : Store {
                override fun getBoolean(key: String, default: Boolean) = p.getBoolean(key, default)
                override fun putBoolean(key: String, value: Boolean) { p.edit().putBoolean(key, value).apply() }
            }
        },
    )

    private val _state = MutableStateFlow(
        SyncSettings(
            autoUpdate = store.getBoolean(AUTO, true),
            onlyCharging = store.getBoolean(CHARGING, true),
            testerMode = store.getBoolean(TESTER, false),
            testChannel = store.getBoolean(CHANNEL, false),
        ),
    )
    val state: StateFlow<SyncSettings> = _state.asStateFlow()
    val value: SyncSettings get() = _state.value

    @Synchronized
    fun update(change: (SyncSettings) -> SyncSettings): SyncSettings {
        val s = change(_state.value).let { if (!it.testerMode) it.copy(testChannel = false) else it }
        store.putBoolean(AUTO, s.autoUpdate)
        store.putBoolean(CHARGING, s.onlyCharging)
        store.putBoolean(TESTER, s.testerMode)
        store.putBoolean(CHANNEL, s.testChannel)
        _state.value = s
        return s
    }

    private companion object {
        const val AUTO = "auto_update"
        const val CHARGING = "only_charging"
        const val TESTER = "tester_mode"
        const val CHANNEL = "test_channel"
    }
}
