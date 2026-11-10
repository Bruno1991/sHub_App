package com.saile.shub.data.field

import com.saile.shub.data.device.SyncHttp
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Tipos de geometria de uma coleta livre (como os de um levantamento no QField). */
enum class SurveyGeometry(val label: String) { POINT("Ponto"), LINE("Linha"), POLYGON("Área") }

/** Dados de campo: gravação local imediata, edição até o envio e envio em lotes quando houver Wi-Fi. */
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

    /**
     * Coleta livre: ponto, linha ou área com categoria e descrição.
     * [points] em (lat, lon); para área, o anel é fechado aqui.
     */
    suspend fun addSurvey(
        geometry: SurveyGeometry, points: List<Pair<Double, Double>>, category: String, notes: String,
        accuracyM: Float?, snappedTo: String?,
    ): FieldRecord {
        require(points.isNotEmpty())
        val r = FieldRecord(
            uuid = UUID.randomUUID().toString(), type = "survey", createdAt = System.currentTimeMillis(),
            lat = points.first().first, lon = points.first().second, accuracyM = accuracyM,
            targetCode = snappedTo, targetLayer = null, title = category,
            payloadJson = JSONObject().put("category", category).put("notes", notes).put("geometry", geometry.name).toString(),
            geometryJson = if (geometry == SurveyGeometry.POINT) null else Geometry.toGeoJson(geometry, points),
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

    suspend fun byUuid(uuid: String) = dao.byUuid(uuid)

    /** Edita título/dados de um registro ainda não enviado. Retorna false se já foi enviado. */
    suspend fun edit(uuid: String, title: String, payload: JSONObject): Boolean {
        val r = dao.byUuid(uuid) ?: return false
        if (r.sentAt != null) return false
        dao.update(r.copy(title = title, payloadJson = payload.toString(), updatedAt = System.currentTimeMillis()))
        return true
    }

    /** Exclui do aparelho. Registros já enviados continuam no servidor. */
    suspend fun delete(uuid: String) = dao.delete(uuid)

    fun photosFor(code: String): Flow<List<FieldRecord>> = dao.observePhotosFor(code)

    suspend fun allRecords(): List<FieldRecord> = dao.all()

    // ---------- rastro GPS ----------

    suspend fun addTrackPoint(p: TrackPoint) = dao.insertPoint(p)

    fun trackPoints(trackId: String): Flow<List<TrackPoint>> = dao.observePoints(trackId)

    /** Fecha o rastro: vira um registro "track" (linha) e os pontos brutos são apagados. Null se curto demais. */
    suspend fun finishTrack(trackId: String, name: String): FieldRecord? {
        val raw = dao.points(trackId)
        dao.deletePoints(trackId)
        if (raw.size < 2) return null
        val lengthM = raw.zipWithNext { a, b -> Geometry.distance(a.lat, a.lon, b.lat, b.lon) }.sum()
        // simplifica (≈2 m) e limita os vértices para caber no envio
        var tol = 2.0
        var keep = Geometry.simplify(raw.map { it.lat to it.lon }, tol)
        while (keep.size > MAX_TRACK_VERTICES) { tol *= 2; keep = Geometry.simplify(raw.map { it.lat to it.lon }, tol) }
        val pts = keep.map { raw[it] }
        val r = FieldRecord(
            uuid = trackId, type = "track", createdAt = pts.first().time,
            lat = pts.first().lat, lon = pts.first().lon, accuracyM = null, targetCode = null, targetLayer = null,
            title = name,
            payloadJson = JSONObject()
                .put("start", pts.first().time).put("end", pts.last().time).put("points", raw.size).put("vertices", pts.size)
                .put("lengthM", lengthM).put("durationS", (pts.last().time - pts.first().time) / 1000)
                .toString(),
            geometryJson = Geometry.toGeoJson(SurveyGeometry.LINE, pts.map { it.lat to it.lon }, pts.map { it.altitude }),
        )
        dao.insert(r)
        return r
    }

    suspend fun discardTrack(trackId: String) = dao.deletePoints(trackId)

    /** Envia tudo o que está pendente em lotes de até 200 registros e ~900 KB. Retorna quantos foram aceitos. */
    suspend fun upload(): Int {
        var sent = 0
        while (true) {
            val pending = dao.unsent(200)
            if (pending.isEmpty()) return sent
            val items = ArrayList<JSONObject>()
            var bytes = 0
            for (r in pending) {
                val j = toJson(r)
                val size = j.toString().length + 1
                if (items.isNotEmpty() && bytes + size > MAX_BATCH_BYTES) break
                items += j; bytes += size
            }
            val body = JSONObject().put("records", JSONArray(items))
            val r = http.json("POST", "/upload", body)
            val ok = r.optJSONArray("uuids")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList()
            if (ok.isEmpty()) return sent
            dao.markSent(ok, System.currentTimeMillis())
            sent += ok.size
        }
    }

    companion object {
        const val MAX_BATCH_BYTES = 900_000
        const val MAX_TRACK_VERTICES = 5_000

        fun toJson(r: FieldRecord): JSONObject = JSONObject()
            .put("uuid", r.uuid).put("type", r.type).put("createdAt", r.createdAt).put("updatedAt", r.updatedAt)
            .put("lat", r.lat).put("lon", r.lon).put("accuracy", r.accuracyM)
            .put("targetCode", r.targetCode).put("targetLayer", r.targetLayer).put("title", r.title)
            .put("data", JSONObject(r.payloadJson))
            .put("geometry", r.geometryJson?.let { JSONObject(it) })
        // fotos ficam no aparelho (galeria); só os metadados sobem
    }
}

/** Geometria GeoJSON (lon, lat) e distância geodésica simples, sem dependências. */
object Geometry {
    fun toGeoJson(type: SurveyGeometry, points: List<Pair<Double, Double>>, altitudes: List<Double?>? = null): String {
        fun coord(i: Int): JSONArray {
            val (lat, lon) = points[i]
            val a = JSONArray().put(lon).put(lat)
            altitudes?.getOrNull(i)?.let { a.put(it) }
            return a
        }
        val coords = JSONArray().apply { points.indices.forEach { put(coord(it)) } }
        return when (type) {
            SurveyGeometry.POINT -> JSONObject().put("type", "Point").put("coordinates", coord(0))
            SurveyGeometry.LINE -> JSONObject().put("type", "LineString").put("coordinates", coords)
            SurveyGeometry.POLYGON -> {
                val ring = JSONArray().apply { points.indices.forEach { put(coord(it)) }; put(coord(0)) }
                JSONObject().put("type", "Polygon").put("coordinates", JSONArray().put(ring))
            }
        }.toString()
    }

    /** Douglas-Peucker em metros (projeção local equiretangular). Devolve os índices mantidos, em ordem. */
    fun simplify(points: List<Pair<Double, Double>>, toleranceM: Double): List<Int> {
        if (points.size < 3) return points.indices.toList()
        val lat0 = Math.toRadians(points.first().first)
        val kx = 111_320.0 * Math.cos(lat0); val ky = 110_540.0
        val xs = DoubleArray(points.size) { points[it].second * kx }
        val ys = DoubleArray(points.size) { points[it].first * ky }
        val keep = BooleanArray(points.size).also { it[0] = true; it[points.lastIndex] = true }
        val stack = ArrayDeque<Pair<Int, Int>>().apply { add(0 to points.lastIndex) }
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            var maxD = 0.0; var idx = -1
            val dx = xs[b] - xs[a]; val dy = ys[b] - ys[a]
            val len2 = dx * dx + dy * dy
            for (i in a + 1 until b) {
                val t = if (len2 == 0.0) 0.0 else (((xs[i] - xs[a]) * dx + (ys[i] - ys[a]) * dy) / len2).coerceIn(0.0, 1.0)
                val ex = xs[a] + t * dx - xs[i]; val ey = ys[a] + t * dy - ys[i]
                val d = Math.sqrt(ex * ex + ey * ey)
                if (d > maxD) { maxD = d; idx = i }
            }
            if (idx >= 0 && maxD > toleranceM) { keep[idx] = true; stack.add(a to idx); stack.add(idx to b) }
        }
        return keep.indices.filter { keep[it] }
    }

    fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_008.8
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
        val h = Math.sin(dp / 2).let { it * it } + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2).let { it * it }
        return 2 * r * Math.asin(Math.sqrt(h))
    }
}
