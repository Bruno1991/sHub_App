package com.saile.shub.feature.sync

import com.saile.shub.data.packages.CatalogArea
import com.saile.shub.data.packages.CatalogRegion
import com.saile.shub.data.packages.PackageKind
import com.saile.shub.data.packages.PackageSync
import com.saile.shub.data.packages.RegionManifest
import com.saile.shub.data.packages.RegionStore
import com.saile.shub.data.packages.RegionUpdate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/**
 * Linhas de região, município, camada satélite e mapa padrão da tela de Atualizações (separadas do [SyncManager] no
 * 2.7.0). Cada recálculo lê o disco agora (o que muda depois de baixar ou remover) e grava junto, sob [lock], para um
 * retrato velho nunca vencer um novo.
 */
internal class PackageRows(private val state: MutableStateFlow<SyncState>, private val store: RegionStore) {
    private val lock = Any()

    /** Últimas áreas conhecidas do servidor por UF (para recalcular as linhas depois de baixar/remover). */
    val remoteAreas = ConcurrentHashMap<String, List<CatalogArea>>()

    /** Último mapa padrão conhecido do servidor (null = não publicado ou Worker antigo). */
    @Volatile var remoteMap: RegionUpdate? = null

    /** Último manifesto do servidor por UF (para a linha da camada satélite). */
    private val remoteBase = ConcurrentHashMap<String, RegionManifest>()

    /** Linha de uma região do catálogo; [known] = manifestos de áreas lidos na mesma verificação. */
    fun regionRow(r: CatalogRegion, activeUf: String?, known: Map<String, RegionManifest?>): RegionRow {
        val key = r.remote.uf.lowercase()
        remoteAreas[key] = r.areas
        remoteBase[key] = r.update.manifest
        return RegionRow(
            r.remote.uf, r.remote.name, r.remote.version, r.update.installed?.version, r.update.pendingBytes,
            activeUf.equals(r.remote.uf, ignoreCase = true), areaRows(r.remote.uf, known),
            satelliteRow(r.update.manifest, r.update.installed),
        )
    }

    /**
     * Linhas de municípios da UF: os do servidor (com o estado no aparelho) e os baixados que saíram do servidor.
     * Pendências pelo que está em disco agora (muda depois de baixar/remover): um manifesto lido por área instalada,
     * a não ser que já venha em [known] (lido na mesma verificação).
     */
    fun areaRows(uf: String, known: Map<String, RegionManifest?> = emptyMap()): List<AreaRow> {
        val remote = remoteAreas[uf.lowercase()].orEmpty()
        val installed = store.installedAreas(uf).associateWith { id -> if (id in known) known[id] else store.installedArea(uf, id) }
        val rows = remote.map { a ->
            val inst = installed[a.id]
            val pending = if (inst == null) a.size else store.pending(a.update.manifest, inst).sumOf { it.size }
            AreaRow(uf.uppercase(), a.id, a.code, a.name, a.version, inst?.version, a.size, pending)
        }
        val gone = installed.filterKeys { id -> remote.none { it.id == id } }.mapNotNull { (id, m) ->
            m?.let { AreaRow(uf.uppercase(), id, it.code, it.name, null, it.version, it.totalSize, 0) }
        }
        return (rows + gone).sortedBy { it.name.lowercase() }
    }

    /** Camada satélite da versão do servidor ([remote]) contra o que está no aparelho ([installed]). */
    fun satelliteRow(remote: RegionManifest, installed: RegionManifest?): SatelliteRow? {
        val f = remote.file(PackageKind.SATELLITE) ?: return null
        // usável = o arquivo bate com o manifesto instalado (de qualquer versão); atual = é o do servidor
        val usable = installed?.let { store.file(it, PackageKind.SATELLITE) } != null
        val current = usable && installed?.file(PackageKind.SATELLITE)?.sha256 == f.sha256
        return SatelliteRow(f.size, store.wantsSatellite(remote.region), usable, if (current) 0 else f.size,
            outdated = usable && !current)
    }

    /** Linha do mapa padrão: o do servidor ([remoteMap]) contra o instalado. */
    fun mapRow(): MapRow? {
        val installed = store.installedMap(RegionManifest.WORLD_MAP)
        val remote = remoteMap?.manifest
        val m = remote ?: installed ?: return null
        val pending = when {
            remote == null -> 0L
            PackageSync.isDowngrade(remote, installed) -> 0L
            else -> store.pending(remote, installed).sumOf { it.size }
        }
        return MapRow(m.name, remote?.version, installed?.version, m.totalSize, pending)
    }

    fun refreshAreas(uf: String) = synchronized(lock) {
        val rows = areaRows(uf)
        state.update { s -> s.copy(regions = s.regions.map { if (it.uf.equals(uf, true)) it.copy(areas = rows) else it }) }
    }

    fun refreshRegion(uf: String) = synchronized(lock) {
        val installed = store.installed(uf)
        val active = store.activeRegion
        val sat = remoteBase[uf.lowercase()]?.let { satelliteRow(it, installed) }
        state.update { s ->
            s.copy(regions = s.regions.map {
                if (it.uf.equals(uf, true)) it.copy(installedVersion = installed?.version, pendingBytes = 0, active = active.equals(uf, true), satellite = sat) else it
            })
        }
    }

    fun refreshMap() = synchronized(lock) {
        val row = mapRow()
        state.update { it.copy(map = row) }
    }

    /** Esquece o que veio do servidor (troca de canal). */
    fun clearRemote() {
        remoteAreas.clear()
        remoteBase.clear()
        remoteMap = null
    }
}
