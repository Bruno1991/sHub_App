package com.saile.shub.data.packages

import org.json.JSONArray
import java.io.Closeable
import java.io.File

/**
 * Camada da rede. [id] é interno ao banco (muda entre versões do pacote); [key] é estável e é por ela que o app
 * guarda as escolhas do eletricista (pipeline/shub_pipeline/network.py, `layer.key`).
 */
data class NetworkLayer(
    val id: Int, val name: String, val kind: String, val geomType: String,
    val count: Long, val minZoom: Double, val color: String, val columns: List<String>,
    val key: String = kind,
)

/**
 * Chave estável das camadas — contrato com o pipeline (`network.layer_keys`): o kind; repetido → kind-2, kind-3…
 * na ordem do id. Bancos sem a coluna `key` (até o pacote de 15/11/2026) ganham aqui a mesma chave que o pipeline
 * gravaria, então a escolha guardada continua valendo quando o banco novo chega.
 */
object LayerKeys {
    fun fallback(layers: List<Pair<Int, String>>): Map<Int, String> {
        val seen = HashMap<String, Int>()
        return layers.sortedBy { it.first }.associate { (id, kind) ->
            val n = (seen[kind] ?: 0) + 1
            seen[kind] = n
            id to if (n == 1) kind else "$kind-$n"
        }
    }
}

/** Elemento para desenho: ponto (lon/lat) ou linhas/polígonos ([parts] intercalados lon,lat). */
data class NetworkFeature(
    val id: Long, val layerId: Int, val kind: String, val code: String?, val label: String,
    val lon: Double, val lat: Double, val parts: List<DoubleArray>?,
)

data class FeatureDetail(val feature: NetworkFeature, val layer: NetworkLayer, val attributes: List<Pair<String, String>>)

data class Viewport(val minLon: Double, val minLat: Double, val maxLon: Double, val maxLat: Double)

/** Leitura da rede elétrica (rede_<uf>.sqlite). Thread-safe. */
class NetworkDb(file: File) : Closeable {
    private val db = ReadOnlyDb(file)

    val layers: List<NetworkLayer> = run {
        val hasKey = "key" in db.query("SELECT name FROM pragma_table_info('layer')") { it.text(0) }
        val rows = db.query(
            "SELECT id, name, kind, geom_type, count, min_zoom, color, columns${if (hasKey) ", key" else ""} FROM layer ORDER BY min_zoom, id",
        ) { r ->
            val cols = JSONArray(r.textOrNull(7) ?: "[]").let { a -> List(a.length()) { a.getString(it) } }
            NetworkLayer(r.int(0), r.text(1), r.text(2), r.text(3), r.long(4), r.double(5), r.text(6), cols,
                key = if (hasKey) r.textOrNull(8).orEmpty() else "")
        }
        val fallback = LayerKeys.fallback(rows.map { it.id to it.kind })
        rows.map { if (it.key.isEmpty()) it.copy(key = fallback.getValue(it.id)) else it }
    }
    private val byId = layers.associateBy { it.id }

    /**
     * Elementos visíveis numa área, só das camadas habilitadas e cujo zoom mínimo foi atingido.
     * [limitPerLayer] protege o desenho em zooms afastados.
     */
    fun query(v: Viewport, zoom: Double, enabled: Set<Int>, limitPerLayer: Int = 6000, cancelled: () -> Boolean = { false }): List<NetworkFeature> {
        val out = ArrayList<NetworkFeature>()
        for (layer in layers) {
            if (layer.id !in enabled || zoom < layer.minZoom || cancelled()) continue
            out += db.query(
                "SELECT f.id, f.kind, f.code, f.label, f.lon, f.lat, f.geom FROM rtree_${layer.id} r JOIN feature f ON f.id = r.id " +
                    "WHERE r.min_lon <= ? AND r.max_lon >= ? AND r.min_lat <= ? AND r.max_lat >= ? LIMIT $limitPerLayer",
                v.maxLon, v.minLon, v.maxLat, v.minLat,
            ) { r ->
                NetworkFeature(r.long(0), layer.id, r.text(1), r.textOrNull(2), r.text(3), r.double(4), r.double(5), r.blobOrNull(6)?.let(Codec::decodeParts))
            }
        }
        return out
    }

    fun detail(id: Long): FeatureDetail? = db.firstOf("SELECT id, layer_id, kind, code, label, lon, lat, geom, props FROM feature WHERE id = ?", id) { r ->
        val layer = byId[r.int(1)] ?: return@firstOf null
        val f = NetworkFeature(r.long(0), layer.id, r.text(2), r.textOrNull(3), r.text(4), r.double(5), r.double(6), r.blobOrNull(7)?.let(Codec::decodeParts))
        val values = JSONArray(r.textOrNull(8) ?: "[]")
        val attrs = layer.columns.indices.mapNotNull { i ->
            val v = values.opt(i)?.toString()?.trim()
            if (v.isNullOrEmpty() || v == "null" || layer.columns[i] in HIDDEN) null else readableKey(layer.columns[i]) to v
        }
        FeatureDetail(f, layer, attrs)
    }

    /** Busca por código de ativo (prefixo, sem acento). */
    fun search(text: String, limit: Int = 30): List<NetworkFeature> {
        val q = Codec.ftsQuery(text) ?: return emptyList()
        val row = { r: ReadOnlyDb.Row -> NetworkFeature(r.long(0), r.int(1), r.text(2), r.textOrNull(3), r.text(4), r.double(5), r.double(6), null) }
        val cols = "f.id, f.layer_id, f.kind, f.code, f.label, f.lon, f.lat"
        // o código exatamente como digitado vem primeiro: com milhares de prefixos ("t12*"), a janela do FTS podia cortá-lo
        // pelo índice FTS com os termos exatos (sem *), depois só o que bate com o digitado — sem varrer a tabela
        val typed = text.trim()
        val exactTerms = Codec.normalize(typed).takeIf { it.isNotEmpty() }
        val exact = exactTerms?.let {
            db.query("SELECT $cols FROM feature_fts JOIN feature f ON f.id = feature_fts.docid WHERE feature_fts MATCH ? LIMIT 50", it, row = row)
                .filter { f -> f.code.equals(typed, ignoreCase = true) || f.label.equals(typed, ignoreCase = true) }
        }.orEmpty()
        val fts = db.query("SELECT $cols FROM feature_fts JOIN feature f ON f.id = feature_fts.docid WHERE feature_fts MATCH ? LIMIT ${limit * 8}", q, row = row)
            // mais curtos (mais parecidos com o digitado) primeiro, depois em ordem alfabética
            .sortedWith(compareBy<NetworkFeature>({ it.label.ifBlank { it.code.orEmpty() }.length }, { it.label.ifBlank { it.code.orEmpty() } }))
        return (exact + fts).distinctBy { it.id }.take(limit)
    }

    fun layer(id: Int) = byId[id]

    override fun close() = db.close()

    companion object {
        /** Nomes de coluna da origem (DBF, truncados em 10 letras) → rótulos legíveis em português. */
        private val LABELS = mapOf(
            "ID" to "ID", "ASSET_ID" to "ID do ativo", "COD_ID" to "Código", "SOURCE_ID" to "ID de origem", "ODI" to "ODI",
            "NAME" to "Nome", "NAME_2" to "Nome (2)", "NAME_CONCA" to "Nome completo", "ALIAS" to "Apelido", "ALIAS_DESC" to "Descrição",
            "NUMBER" to "Número", "NUMERO_OPERATIVO" to "Número operativo", "SIGLA_DA_S" to "Sigla da subestação",
            "OWNER_TYPE" to "Proprietário", "OWNER_NAME" to "Empresa/regional", "COMPANY_AM" to "Empresa",
            "DATE_INSTA" to "Data de instalação", "DATE_ACQUI" to "Data de aquisição", "DATE_MANUF" to "Data de fabricação",
            "MANUFACTUR" to "Fabricante", "MANUFACT1" to "Fabricante (2)", "MATERIAL" to "Material", "MATERIAL_1" to "Material (2)",
            "USAGE" to "Uso", "USE" to "Uso", "TYPE" to "Tipo", "CLASS" to "Classe", "SIZE" to "Tamanho", "WEIGHT" to "Peso",
            "ALTURA" to "Altura", "CARREGAMEN" to "Carregamento", "ESFORÇO" to "Esforço", "RATED_STRE" to "Esforço nominal",
            "CIRCUIT_ID" to "Circuito", "CIRCUIT_2" to "Circuito (2)", "CIRCUITO" to "Circuito", "NETWORK_TY" to "Tipo de rede",
            "NOMINAL_VO" to "Tensão nominal", "TENSÃO_PRI" to "Tensão primária", "TENSÃO_SEC" to "Tensão secundária",
            "FASEAMENTO" to "Faseamento", "QTDFASES" to "Nº de fases", "BITOLA" to "Bitola", "FORMAÇÃO" to "Formação",
            "STRANDING" to "Encordoamento", "SPEC_NAME" to "Especificação", "SPEC_NAME_" to "Especificação (2)", "SPECIFICAT" to "Especificação",
            "NOME_ESPEC" to "Especificação", "KVA" to "Potência (kVA)", "POTÊNCIA" to "Potência", "Potência" to "Potência",
            "TIPOUNIDADE" to "Tipo de unidade", "CAPACITANC" to "Capacitância", "IMPEDÂNCIA" to "Impedância",
            "RESISTANCE" to "Resistência", "RESISTAN1" to "Resistência (2)", "BANK_CONFI" to "Configuração do banco",
            "CONFIGURAT" to "Configuração", "LOAD_SID1" to "Lado da carga", "STYLE_SUBC" to "Estado/estilo", "STYLE_SUBC_2" to "Estado/estilo (2)",
            "OPERATING_" to "Estado operativo", "SCADA_TYPE" to "Telecomando (SCADA)", "GROUNDED_I" to "Aterrado",
            "ELECTRIC_F" to "Função elétrica", "MINIMUM_BE" to "Raio mínimo", "ABRIGADA" to "Abrigada", "POSICIONAM" to "Posicionamento",
            "QUANTIDADE" to "Quantidade", "CÓDIGO_DO_" to "Código da estrutura", "NÚMERO_DE_" to "Número de série",
            "TIPO_DA_TO" to "Tipo de torre", "TIPO_DE_BA" to "Tipo de base", "TIPO_DE_CA" to "Tipo de cabo",
            "TIPO_DE_ES" to "Tipo de estrutura", "TIPO_DE_IS" to "Tipo de isolador", "TIPO_DE_PO" to "Tipo de poste",
            "TUC_TI_CM_" to "TUC/TI", "CM" to "CM", "COORDENADA" to "Coordenada", "REMARKS" to "Observações",
        )

        /** Colunas internas de migração, sem utilidade em campo. */
        private val HIDDEN = setOf("ATOS_MIG1", "ATOS_MIG2", "ATOS_MIG3", "ATOS_MIGRA")

        /** Rótulo conhecido ou, na falta, "NUMERO_OPERATIVO" → "Numero operativo". */
        fun readableKey(k: String): String = LABELS[k] ?: k.replace('_', ' ').trim().lowercase().replaceFirstChar { it.uppercase() }
    }
}
