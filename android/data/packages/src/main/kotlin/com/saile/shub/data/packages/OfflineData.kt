package com.saile.shub.data.packages

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.io.File

/** Área (município) instalada da região ativa: mosaico de alta resolução e endereços dela (2.4.0). */
data class ActiveArea(
    val manifest: RegionManifest,
    val satelliteDetail: File?,
    val addresses: AddressDb?,
) {
    val id: String get() = manifest.area.orEmpty()
    val code: String? get() = manifest.code
}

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
    /** Endereço offline do pacote base (legado, até o 2.3.x); desde o 2.4.0 os endereços vêm por área. */
    val addresses: AddressDb? = null,
    /** Municípios baixados pelo usuário, em ordem de nome. */
    val areas: List<ActiveArea> = emptyList(),
    /** Mapa padrão mundial (raiz do Drive, 2.7.0); quando instalado, é a camada Padrão no lugar do [basemap]. */
    val worldBasemap: File? = null,
    /** O mapa mundial é imagem (raster) e não vetorial: sem rótulos próprios (lido do cabeçalho do PMTiles). */
    val worldBasemapRaster: Boolean = false,
    /** O usuário pediu a camada satélite desta UF (opcional desde o 2.7.0). */
    val satelliteWanted: Boolean = true,
) {
    /** Mosaicos de alta resolução a desenhar por cima do Sentinel-2: o do base (legado) e o de cada área. */
    val satelliteDetails: List<File> get() = listOfNotNull(satelliteDetail) + areas.mapNotNull { it.satelliteDetail }

    /**
     * Banco de endereços para o ponto: o da área do município [code] (do MunicipalityDb); senão o da primeira área
     * cujo retângulo contém o ponto; senão o do pacote base (legado).
     */
    fun addressesFor(code: String?, lat: Double, lon: Double): AddressDb? =
        AreaChoice.pick(areas.filter { it.addresses != null }, code, lat, lon, { it.code }, { it.manifest.bounds })?.addresses ?: addresses

    val uf: String get() = manifest.region

    /** Arquivos do pacote base que faltam no aparelho (a camada satélite só conta se o usuário a pediu). */
    val missing: List<PackageKind>
        get() = PackageKind.entries.filter { k -> manifest.file(k) != null && !has(k) && (k != PackageKind.SATELLITE || satelliteWanted) }

    fun has(kind: PackageKind): Boolean = when (kind) {
        PackageKind.BASEMAP -> basemap != null
        PackageKind.SATELLITE -> satellite != null
        PackageKind.SATELLITE_DETAIL -> satelliteDetail != null
        PackageKind.NETWORK -> network != null
        PackageKind.CLIENTS -> clients != null
        PackageKind.MUNICIPALITIES -> municipalities != null
        PackageKind.ADDRESSES -> addresses != null
        PackageKind.WORLD_BASEMAP -> worldBasemap != null
    }
}

/** Região instalada no aparelho (para escolher qual usar). */
data class InstalledRegion(val uf: String, val name: String, val version: String)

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
        // um manifesto lido e verificado, reaproveitado para todos os arquivos do pacote base
        fun file(kind: PackageKind) = store.file(m!!, kind)
        val world = store.installedMap(RegionManifest.WORLD_MAP, verifier)?.let { store.file(it, PackageKind.WORLD_BASEMAP) }
        _active.value = if (uf == null || m == null) null else ActiveRegion(
            manifest = m,
            basemap = file(PackageKind.BASEMAP),
            satellite = file(PackageKind.SATELLITE),
            satelliteDetail = file(PackageKind.SATELLITE_DETAIL),
            network = file(PackageKind.NETWORK)?.let { runCatching { NetworkDb(it) }.getOrNull() },
            clients = file(PackageKind.CLIENTS)?.let { runCatching { ClientsDb(it) }.getOrNull() },
            municipalities = file(PackageKind.MUNICIPALITIES)?.let { runCatching { MunicipalityDb(it, uf) }.getOrNull() },
            addresses = file(PackageKind.ADDRESSES)?.let { runCatching { AddressDb(it) }.getOrNull() },
            areas = store.installedAreas(uf).mapNotNull { id ->
                val am = store.installedArea(uf, id, verifier) ?: return@mapNotNull null
                ActiveArea(  // um manifesto lido e verificado por área, reaproveitado para os arquivos
                    manifest = am,
                    satelliteDetail = store.file(am, PackageKind.SATELLITE_DETAIL),
                    addresses = store.file(am, PackageKind.ADDRESSES)?.let { runCatching { AddressDb(it) }.getOrNull() },
                )
            }.sortedBy { it.manifest.name.lowercase() },
            worldBasemap = world,
            worldBasemapRaster = world?.let { PmtilesHeader.read(it)?.isRaster } ?: false,
            satelliteWanted = store.wantsSatellite(uf),
        )
        previous?.databases()?.forEach { runCatching { it.close() } }
        _ready.value = true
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

/** Bancos abertos de um estado (para fechar quando ele é substituído). */
internal fun ActiveRegion.databases(): List<Closeable> =
    listOfNotNull(network, clients, municipalities, addresses) + areas.mapNotNull { it.addresses }

/** Escolha da área para um ponto (função pura, testada na JVM). */
object AreaChoice {
    /**
     * Pelo código IBGE do município. Com o código conhecido e o município não baixado: null (o banco do vizinho só
     * cobre ~110 m além da divisa e esconderia o banco antigo da UF). Só sem código (fora da malha, banco de
     * municípios ausente) vale a primeira área cujo [boundsOf] contém o ponto.
     */
    fun <T> pick(items: List<T>, code: String?, lat: Double, lon: Double, codeOf: (T) -> String?, boundsOf: (T) -> DoubleArray): T? {
        if (code != null) return items.firstOrNull { codeOf(it) == code }
        return items.firstOrNull { b -> boundsOf(b).let { it.size >= 4 && lon >= it[0] && lat >= it[1] && lon <= it[2] && lat <= it[3] } }
    }
}
