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
    /** Mosaico de alta resolução de parte da região (por cima do [satellite]). */
    val satelliteDetail: File?,
    val network: NetworkDb?,
    val clients: ClientsDb?,
    val municipalities: MunicipalityDb?,
    /** Endereço offline (rua, bairro) para o sFoto; null em pacotes antigos sem enderecos_<uf>.sqlite. */
    val addresses: AddressDb? = null,
) {
    val uf: String get() = manifest.region
    val missing: List<PackageKind> get() = PackageKind.entries.filter { k -> manifest.file(k) != null && !has(k) }

    fun has(kind: PackageKind): Boolean = when (kind) {
        PackageKind.BASEMAP -> basemap != null
        PackageKind.SATELLITE -> satellite != null
        PackageKind.SATELLITE_DETAIL -> satelliteDetail != null
        PackageKind.NETWORK -> network != null
        PackageKind.CLIENTS -> clients != null
        PackageKind.MUNICIPALITIES -> municipalities != null
        PackageKind.ADDRESSES -> addresses != null
    }
}

/** Região instalada no aparelho (para escolher qual usar). */
data class InstalledRegion(val uf: String, val name: String, val version: String)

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
            satelliteDetail = store.installedFile(uf, PackageKind.SATELLITE_DETAIL),
            network = store.installedFile(uf, PackageKind.NETWORK)?.let { runCatching { NetworkDb(it) }.getOrNull() },
            clients = store.installedFile(uf, PackageKind.CLIENTS)?.let { runCatching { ClientsDb(it) }.getOrNull() },
            municipalities = store.installedFile(uf, PackageKind.MUNICIPALITIES)?.let { runCatching { MunicipalityDb(it, uf) }.getOrNull() },
            addresses = store.installedFile(uf, PackageKind.ADDRESSES)?.let { runCatching { AddressDb(it) }.getOrNull() },
        )
        previous?.let { p -> listOfNotNull(p.network, p.clients, p.municipalities, p.addresses).forEach { runCatching { it.close() } } }
    }

    /** Regiões instaladas com assinatura válida, em ordem de UF. */
    fun installedRegions(): List<InstalledRegion> = store.installedRegions().mapNotNull { uf ->
        store.installed(uf, verifier)?.let { InstalledRegion(it.region, it.name, it.version) }
    }

    /** Troca a região em uso (escolha persistida) e reabre os bancos. Chamar fora da thread principal. */
    fun select(uf: String) {
        if (store.activeRegion.equals(uf, ignoreCase = true) && _active.value?.uf.equals(uf, ignoreCase = true)) return
        store.activeRegion = uf
        reload()
    }
}
