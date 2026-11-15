package com.saile.shub.data.packages

import com.saile.shub.core.common.Formats
import org.json.JSONObject
import java.io.File
import java.time.ZoneId

/** Texto do que vem dentro de um PMTiles (metadados JSON), já sem HTML. */
data class PmtilesInfo(val header: PmtilesHeader, val description: String?, val attribution: String?) {
    companion object {
        fun read(file: File): PmtilesInfo? {
            val h = PmtilesHeader.read(file) ?: return null
            val meta = PmtilesHeader.metadata(file, h)
            return PmtilesInfo(h, meta?.text("description"), meta?.text("attribution"))
        }

        private fun JSONObject.text(key: String) =
            optString(key).replace(Regex("<[^>]*>"), "").replace(Regex("\\s+"), " ").trim().takeIf { it.isNotEmpty() }
    }
}

/** Linhas do submenu de versão de cada banco (Configurações do sGis → Dados da região). */
object PackageDetails {

    fun rows(
        manifest: RegionManifest,
        file: PackageFile,
        pmtiles: PmtilesInfo? = null,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<Pair<String, String>> = buildList {
        add("Versão do pacote" to manifest.version)
        manifest.createdAtMillis?.let { add("Gerado em" to Formats.dateTime(it, zone)) }
        add("Tamanho" to Formats.bytes(file.size))
        add("SHA-256" to file.sha256.take(12) + "…")
        source(file.kind, manifest.attribution)?.let { add("Fonte" to it) }
        pmtiles?.let { p ->
            add("Zoom" to "${p.header.minZoom} a ${p.header.maxZoom}")
            add("Tiles" to p.header.tileTypeName)
            p.description?.let { add("Descrição" to it) }
            p.attribution?.let { add("Atribuição" to it) }
        }
    }

    /** Fonte de cada banco: a atribuição do manifesto que corresponde ao tipo (ou a origem conhecida). */
    fun source(kind: PackageKind, attribution: List<String>): String? {
        fun find(vararg words: String) = attribution.firstOrNull { a -> words.any { a.contains(it, ignoreCase = true) } }
        return when (kind) {
            PackageKind.NETWORK -> "Base GPKG da distribuidora"
            PackageKind.CLIENTS -> "Cadastro de clientes (UCs) da distribuidora"
            PackageKind.MUNICIPALITIES -> find("IBGE")
            PackageKind.BASEMAP, PackageKind.WORLD_BASEMAP -> find("OpenStreetMap", "Protomaps")
            PackageKind.SATELLITE -> find("Sentinel", "Copernicus", "Google", "Esri", "CBERS")
            PackageKind.SATELLITE_DETAIL -> find("CBERS", "INPE")
            PackageKind.ADDRESSES -> "Ruas do OpenStreetMap e setores censitários/endereços do IBGE (Censo 2022)"
        }
    }
}
