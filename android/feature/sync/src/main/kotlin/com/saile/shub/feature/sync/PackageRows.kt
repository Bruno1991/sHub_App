package com.saile.shub.feature.sync

import com.saile.shub.data.packages.CatalogRegion
import com.saile.shub.data.packages.RegionStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Linhas de região da tela de Atualizações (separadas do [SyncManager] no 2.7.0; desde o 2.9.0 só o pacote da UF:
 * sem municípios, camada satélite nem mapa da raiz). Cada recálculo lê o disco agora (o que muda depois de baixar) e
 * grava junto, sob [lock], para um retrato velho nunca vencer um novo.
 */
internal class PackageRows(private val state: MutableStateFlow<SyncState>, private val store: RegionStore) {
    private val lock = Any()

    /** Linha de uma região do catálogo. */
    fun regionRow(r: CatalogRegion, activeUf: String?): RegionRow = RegionRow(
        r.remote.uf, r.remote.name, r.remote.version, r.update.installed?.version, r.update.pendingBytes,
        activeUf.equals(r.remote.uf, ignoreCase = true),
    )

    /** Depois de baixar: versão instalada e região em uso pelo disco, nada pendente. */
    fun refreshRegion(uf: String) = synchronized(lock) {
        val installed = store.installed(uf)
        val active = store.activeRegion
        state.update { s ->
            s.copy(regions = s.regions.map {
                if (it.uf.equals(uf, true)) it.copy(installedVersion = installed?.version, pendingBytes = 0, active = active.equals(uf, true)) else it
            })
        }
    }
}
