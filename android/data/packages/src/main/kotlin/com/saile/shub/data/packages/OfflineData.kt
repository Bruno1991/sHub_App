package com.saile.shub.data.packages

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.io.File

/** Tudo o que a região ativa oferece offline. Campos nulos = pacote ainda não instalado. */
data class ActiveRegion(
    val manifest: RegionManifest,
    /** Mapa base vetorial da UF (padrao_<uf>: OpenStreetMap, esquema Protomaps v4); raster não é desenhado. */
    val basemap: File?,
    val network: NetworkDb?,
    val clients: ClientsDb?,
    val municipalities: MunicipalityDb?,
    /** Camada de endereços da UF: logradouros (busca), setores do IBGE, ruas do OSM e pontos do CNEFE. */
    val addresses: AddressDb? = null,
) {
    /** Município do ponto: pelo banco de endereços (setor censitário) ou, em pacote antigo, pela malha da região. */
    fun municipalityAt(lat: Double, lon: Double): Municipality? =
        addresses?.municipality(lat, lon) ?: municipalities?.find(lat, lon)

    /** Créditos dos dados instalados, lidos do manifesto assinado da UF. */
    val attribution: List<String> get() = manifest.attribution.distinct()

    /** UF do município: pelos 2 primeiros dígitos do código IBGE; senão a da região. */
    fun ufOf(m: Municipality): String = IbgeUf.sigla(m.code) ?: uf.uppercase()

    /** "Cacoal - RO" do ponto; null fora da região. */
    fun locate(lat: Double, lon: Double): String? = municipalityAt(lat, lon)?.let { "${it.name} - ${ufOf(it)}" }

    val uf: String get() = manifest.region

    /** Arquivos do pacote que faltam no aparelho. */
    val missing: List<PackageKind>
        get() = PackageKind.entries.filter { k -> manifest.file(k) != null && !has(k) }

    fun has(kind: PackageKind): Boolean = when (kind) {
        PackageKind.BASEMAP -> basemap != null
        PackageKind.NETWORK -> network != null
        PackageKind.CLIENTS -> clients != null
        PackageKind.MUNICIPALITIES -> municipalities != null
        PackageKind.ADDRESSES -> addresses != null
    }
}

/**
 * Repositório único dos dados offline. Abre os bancos da região ativa e os reabre depois de uma
 * atualização ([reload]); os bancos antigos são fechados só depois que o novo estado é publicado. Quem ainda tem o
 * estado anterior não falha: banco fechado responde vazio (ReadOnlyDb).
 */
class OfflineData(private val store: RegionStore, private val verifier: ManifestVerifier) {
    private val _active = MutableStateFlow<ActiveRegion?>(null)
    val active: StateFlow<ActiveRegion?> = _active.asStateFlow()

    /** A primeira leitura do disco terminou: [active] nulo daqui em diante quer dizer "sem região", não "carregando". */
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    @Synchronized
    fun reload() {
        val previous = _active.value
        val uf = store.activeRegion
        val m = uf?.let { store.installed(it, verifier) }
        // um manifesto lido e verificado, reaproveitado para todos os arquivos do pacote
        fun file(kind: PackageKind) = store.file(m!!, kind)
        _active.value = if (uf == null || m == null) null else ActiveRegion(
            manifest = m,
            // mapa do Google raster com o tipo "basemap" (pacote mal rotulado) não é desenhado: o estilo é vetorial
            basemap = file(PackageKind.BASEMAP)?.takeUnless { PmtilesHeader.read(it)?.isRaster == true },
            network = file(PackageKind.NETWORK)?.let { runCatching { NetworkDb(it) }.getOrNull() },
            clients = file(PackageKind.CLIENTS)?.let { runCatching { ClientsDb(it) }.getOrNull() },
            municipalities = file(PackageKind.MUNICIPALITIES)?.let { runCatching { MunicipalityDb(it, uf) }.getOrNull() },
            addresses = file(PackageKind.ADDRESSES)?.let { runCatching { AddressDb(it) }.getOrNull() },
        )
        previous?.databases()?.forEach { runCatching { it.close() } }
        _ready.value = true
    }

    /** Troca a região em uso (escolha persistida) e reabre os bancos. Chamar fora da thread principal. */
    fun select(uf: String) {
        if (store.activeRegion.equals(uf, ignoreCase = true) && _active.value?.uf.equals(uf, ignoreCase = true)) return
        store.activeRegion = uf
        reload()
    }
}

/** Bancos abertos de um estado (para fechar quando ele é substituído). */
internal fun ActiveRegion.databases(): List<Closeable> =
    listOfNotNull(network, clients, municipalities, addresses)

/** Sigla da UF pelo código IBGE do município (2 primeiros dígitos). */
object IbgeUf {
    private val BY_CODE = mapOf(
        "11" to "RO", "12" to "AC", "13" to "AM", "14" to "RR", "15" to "PA", "16" to "AP", "17" to "TO",
        "21" to "MA", "22" to "PI", "23" to "CE", "24" to "RN", "25" to "PB", "26" to "PE", "27" to "AL", "28" to "SE",
        "29" to "BA", "31" to "MG", "32" to "ES", "33" to "RJ", "35" to "SP", "41" to "PR", "42" to "SC", "43" to "RS",
        "50" to "MS", "51" to "MT", "52" to "GO", "53" to "DF",
    )

    fun sigla(code: String?): String? = code?.takeIf { it.length >= 2 }?.let { BY_CODE[it.take(2)] }
}
