package com.saile.shub.data.packages

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** Tudo o que a região ativa oferece offline. Campos nulos = pacote ainda não instalado. */
data class ActiveRegion(
    val manifest: RegionManifest,
    val basemap: File?,
    val satellite: File?,
    val network: NetworkDb?,
    val clients: ClientsDb?,
    val municipalities: MunicipalityDb?,
) {
    val uf: String get() = manifest.region
    val missing: List<PackageKind> get() = PackageKind.entries.filter { k ->
        when (k) {
            PackageKind.BASEMAP -> basemap == null
            PackageKind.SATELLITE -> satellite == null
            PackageKind.NETWORK -> network == null
            PackageKind.CLIENTS -> clients == null
            PackageKind.MUNICIPALITIES -> municipalities == null
        } && manifest.file(k) != null
    }
}

/**
 * Repositório único dos dados offline. Abre os bancos da região ativa e os reabre depois de uma
 * atualização ([reload]); os bancos antigos são fechados só depois que o novo estado é publicado.
 */
class OfflineData(private val store: RegionStore, private val verifier: ManifestVerifier) {
    private val _active = MutableStateFlow<ActiveRegion?>(null)
    val active: StateFlow<ActiveRegion?> = _active.asStateFlow()

    @Synchronized
    fun reload() {
        val previous = _active.value
        val uf = store.activeRegion
        val m = uf?.let { store.installed(it, verifier) }
        _active.value = if (uf == null || m == null) null else ActiveRegion(
            manifest = m,
            basemap = store.installedFile(uf, PackageKind.BASEMAP),
            satellite = store.installedFile(uf, PackageKind.SATELLITE),
            network = store.installedFile(uf, PackageKind.NETWORK)?.let { runCatching { NetworkDb(it) }.getOrNull() },
            clients = store.installedFile(uf, PackageKind.CLIENTS)?.let { runCatching { ClientsDb(it) }.getOrNull() },
            municipalities = store.installedFile(uf, PackageKind.MUNICIPALITIES)?.let { runCatching { MunicipalityDb(it, uf) }.getOrNull() },
        )
        previous?.let { p -> listOfNotNull(p.network, p.clients, p.municipalities).forEach { runCatching { it.close() } } }
    }
}
