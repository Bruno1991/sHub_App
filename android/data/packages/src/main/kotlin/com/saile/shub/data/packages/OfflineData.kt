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
    /** Mapa padrão da UF (2.8.0: Google, raster; até o 2.7: OpenStreetMap vetorial). */
    val basemap: File?,
    val satellite: File?,
    /** Mosaico de alta resolução de parte da região (por cima do [satellite]). */
    val satelliteDetail: File?,
    val network: NetworkDb?,
    val clients: ClientsDb?,
    val municipalities: MunicipalityDb?,
    /** Banco de endereços do pacote da UF (2.8.0: CNEFE com o município; até o 2.3, sem município). */
    val addresses: AddressDb? = null,
    /** Municípios baixados pelo usuário, em ordem de nome. */
    val areas: List<ActiveArea> = emptyList(),
    /** Mapa padrão da raiz do Drive (2.8.0: Google, Brasil); quando instalado, é a camada Padrão no lugar do [basemap]. */
    val worldBasemap: File? = null,
    /** O mapa da raiz é imagem (raster) e não vetorial: sem rótulos próprios (lido do cabeçalho do PMTiles). */
    val worldBasemapRaster: Boolean = false,
    /** Banco de endereços de um pacote da raiz (organização experimental de 16/11; hoje os endereços vêm por UF). */
    val rootAddresses: AddressDb? = null,
    /** O padrão da UF é imagem (raster, Google) e não vetorial (lido do cabeçalho do PMTiles). */
    val basemapRaster: Boolean = false,
    /** Créditos do pacote da raiz instalado (mapa padrão e endereços), lidos do manifesto assinado. */
    val rootAttribution: List<String> = emptyList(),
    /** O usuário pediu a camada satélite desta UF (opcional desde o 2.7.0). */
    val satelliteWanted: Boolean = true,
) {
    /** Mosaicos de alta resolução a desenhar por cima do Sentinel-2: o do base (legado) e o de cada área. */
    val satelliteDetails: List<File> get() = listOfNotNull(satelliteDetail) + areas.mapNotNull { it.satelliteDetail }

    /**
     * Banco de endereços para o ponto (vale em qualquer camada, no sGis e no sFoto): o da UF (2.8.0); sem ele, o da
     * raiz; senão o da área do município [code] ou o da primeira área cujo retângulo contém o ponto (2.4 a 2.7).
     */
    fun addressesFor(code: String?, lat: Double, lon: Double): AddressDb? = addresses ?: rootAddresses
        ?: AreaChoice.pick(areas.filter { it.addresses != null }, code, lat, lon, { it.code }, { it.manifest.bounds })?.addresses

    /** Município do ponto: pelo banco de endereços (setor censitário) ou, em pacote antigo, pela malha da região. */
    fun municipalityAt(lat: Double, lon: Double): Municipality? =
        addresses?.municipality(lat, lon) ?: rootAddresses?.municipality(lat, lon) ?: municipalities?.find(lat, lon)

    /** Créditos de tudo o que está instalado: raiz (mapa e endereços), pacote da UF e municípios, sem repetidos. */
    val attribution: List<String>
        get() = (rootAttribution + manifest.attribution + areas.flatMap { it.manifest.attribution }).distinct()

    /** UF do município: pelos 2 primeiros dígitos do código IBGE (o banco da raiz junta UFs); senão a da região. */
    fun ufOf(m: Municipality): String = IbgeUf.sigla(m.code) ?: uf.uppercase()

    /** "Cacoal - RO" do ponto; null fora da região. */
    fun locate(lat: Double, lon: Double): String? = municipalityAt(lat, lon)?.let { "${it.name} - ${ufOf(it)}" }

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
        val base = if (m != null) file(PackageKind.BASEMAP) else null
        val root = store.installedMap(RegionManifest.WORLD_MAP, verifier)
        val world = root?.let { store.file(it, PackageKind.WORLD_BASEMAP) }
        _active.value = if (uf == null || m == null) null else ActiveRegion(
            manifest = m,
            basemap = base,
            basemapRaster = isRaster(base),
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
            worldBasemapRaster = isRaster(world),
            rootAddresses = root?.let { store.file(it, PackageKind.ADDRESSES) }?.let { runCatching { AddressDb(it) }.getOrNull() },
            rootAttribution = root?.attribution.orEmpty(),
            satelliteWanted = store.wantsSatellite(uf),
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

/** O PMTiles é imagem (raster) e não vetorial, pelo cabeçalho; sem arquivo, false. */
private fun isRaster(file: java.io.File?): Boolean = file?.let { PmtilesHeader.read(it)?.isRaster } ?: false

/** Bancos abertos de um estado (para fechar quando ele é substituído). */
internal fun ActiveRegion.databases(): List<Closeable> =
    listOfNotNull(network, clients, municipalities, addresses, rootAddresses) + areas.mapNotNull { it.addresses }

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
