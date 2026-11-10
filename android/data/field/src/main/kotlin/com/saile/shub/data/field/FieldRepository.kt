package com.saile.shub.data.field

import com.saile.shub.data.device.SyncHttp
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Dados de campo: gravação local imediata e envio em lotes quando houver Wi-Fi. */
class FieldRepository(private val dao: FieldDao, private val http: SyncHttp) {

    val records: Flow<List<FieldRecord>> = dao.observeRecords()
    val unsentCount: Flow<Int> = dao.observeUnsentCount()

    suspend fun addAnomaly(
        title: String, anomaly: String, severity: String, notes: String,
        lat: Double?, lon: Double?, accuracyM: Float?, targetCode: String?, targetLayer: String?, photos: List<String>,
    ): FieldRecord {
        val r = FieldRecord(
            uuid = UUID.randomUUID().toString(), type = "anomaly", createdAt = System.currentTimeMillis(),
            lat = lat, lon = lon, accuracyM = accuracyM, targetCode = targetCode, targetLayer = targetLayer, title = title,
            payloadJson = JSONObject().put("anomaly", anomaly).put("severity", severity).put("notes", notes).toString(),
            photoUris = JSONArray(photos).toString(),
        )
        dao.insert(r)
        return r
    }

    /** Metadados da foto (a imagem fica no aparelho, em Pictures/sHub). */
    suspend fun addPhoto(
        uri: String, lat: Double?, lon: Double?, accuracyM: Float?, headingDeg: Int?,
        targetCode: String?, targetLayer: String?, note: String, stamp: List<String>,
    ) = dao.insert(
        FieldRecord(
            uuid = UUID.randomUUID().toString(), type = "photo", createdAt = System.currentTimeMillis(),
            lat = lat, lon = lon, accuracyM = accuracyM, targetCode = targetCode, targetLayer = targetLayer,
            title = "Foto" + (targetCode?.let { " · $it" } ?: ""),
            payloadJson = JSONObject().put("heading", headingDeg).put("note", note).put("stamp", JSONArray(stamp)).toString(),
            photoUris = JSONArray(listOf(uri)).toString(),
        )
    )

    suspend fun markVisit(livro: String, rota: String, cdc: String, status: VisitStatus, note: String, lat: Double?, lon: Double?) {
        val now = System.currentTimeMillis()
        dao.upsertVisit(RouteVisit(livro, rota, cdc, status, note, now, lat, lon))
        dao.insert(
            FieldRecord(
                uuid = UUID.randomUUID().toString(), type = "route_visit", createdAt = now, lat = lat, lon = lon, accuracyM = null,
                targetCode = cdc, targetLayer = "UC", title = "UC $cdc",
                payloadJson = JSONObject().put("livro", livro).put("rota", rota).put("status", status.name).put("note", note).toString(),
            )
        )
    }

    suspend fun clearVisit(livro: String, rota: String, cdc: String) = dao.clearVisit(livro, rota, cdc)

    fun visits(livro: String, rota: String): Flow<List<RouteVisit>> = dao.observeVisits(livro, rota)

    val progress: Flow<List<RouteProgress>> = dao.observeProgress()

    /** Recomeça a rota (novo ciclo de leitura). Os registros já enviados continuam no servidor. */
    suspend fun resetRoute(livro: String, rota: String) = dao.resetRoute(livro, rota)

    /** Envia tudo o que está pendente (lotes de até 200). Retorna quantos foram aceitos. */
    suspend fun upload(): Int {
        var sent = 0
        while (true) {
            val batch = dao.unsent(200)
            if (batch.isEmpty()) return sent
            val body = JSONObject().put("records", JSONArray(batch.map(::toJson)))
            val r = http.json("POST", "/upload", body)
            val ok = r.optJSONArray("uuids")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList()
            if (ok.isEmpty()) return sent
            dao.markSent(ok, System.currentTimeMillis())
            sent += ok.size
        }
    }

    companion object {
        fun toJson(r: FieldRecord): JSONObject = JSONObject()
            .put("uuid", r.uuid).put("type", r.type).put("createdAt", r.createdAt)
            .put("lat", r.lat).put("lon", r.lon).put("accuracy", r.accuracyM)
            .put("targetCode", r.targetCode).put("targetLayer", r.targetLayer).put("title", r.title)
            .put("data", JSONObject(r.payloadJson))
        // fotos ficam no aparelho (galeria); só os metadados sobem
    }
}
