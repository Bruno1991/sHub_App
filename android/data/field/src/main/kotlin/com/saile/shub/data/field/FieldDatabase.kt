package com.saile.shub.data.field

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * Registro criado em campo. Editável enquanto não foi enviado; depois de enviado vira histórico (sem conflito no servidor).
 * [type]: "anomaly" (anomalia em ativo), "survey" (ponto/linha/área coletado), "track" (rastro GPS), "photo" (metadados do sFoto).
 * [lat]/[lon]: ponto de referência (o ponto em si, ou o 1º vértice); [geometryJson]: geometria GeoJSON completa de linhas e áreas.
 */
@Entity(tableName = "field_record", indices = [Index("sentAt"), Index("type"), Index("targetCode")])
data class FieldRecord(
    @PrimaryKey val uuid: String,
    val type: String,
    val createdAt: Long,
    val lat: Double?,
    val lon: Double?,
    val accuracyM: Float?,
    val targetCode: String?,
    val targetLayer: String?,
    val title: String,
    val payloadJson: String,
    val photoUris: String = "[]",
    val geometryJson: String? = null,
    val updatedAt: Long? = null,
    val sentAt: Long? = null,
)

/** Ponto do rastro, gravado na hora (sobrevive a fechar o app); vira um registro "track" ao encerrar. */
@Entity(tableName = "track_point", indices = [Index("trackId")])
data class TrackPoint(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trackId: String,
    val time: Long,
    val lat: Double,
    val lon: Double,
    val altitude: Double?,
    val accuracyM: Float?,
    val speedMs: Float?,
)

@Dao
interface FieldDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(r: FieldRecord)

    @Update
    suspend fun update(r: FieldRecord)

    @Query("DELETE FROM field_record WHERE uuid = :uuid")
    suspend fun delete(uuid: String)

    @Query("SELECT * FROM field_record WHERE uuid = :uuid")
    suspend fun byUuid(uuid: String): FieldRecord?

    @Query("SELECT * FROM field_record ORDER BY createdAt DESC")
    fun observeRecords(): Flow<List<FieldRecord>>

    @Query("SELECT * FROM field_record ORDER BY createdAt")
    suspend fun all(): List<FieldRecord>

    @Query("SELECT * FROM field_record WHERE type = 'photo' AND targetCode = :code ORDER BY createdAt DESC")
    fun observePhotosFor(code: String): Flow<List<FieldRecord>>

    @Query("SELECT * FROM field_record WHERE sentAt IS NULL ORDER BY createdAt LIMIT :limit")
    suspend fun unsent(limit: Int): List<FieldRecord>

    @Query("SELECT count(*) FROM field_record WHERE sentAt IS NULL")
    fun observeUnsentCount(): Flow<Int>

    @Query("UPDATE field_record SET sentAt = :at WHERE uuid IN (:uuids)")
    suspend fun markSent(uuids: List<String>, at: Long)

    @Insert
    suspend fun insertPoint(p: TrackPoint)

    @Query("SELECT * FROM track_point WHERE trackId = :trackId ORDER BY time")
    suspend fun points(trackId: String): List<TrackPoint>

    @Query("SELECT * FROM track_point WHERE trackId = :trackId ORDER BY time")
    fun observePoints(trackId: String): Flow<List<TrackPoint>>

    @Query("DELETE FROM track_point WHERE trackId = :trackId")
    suspend fun deletePoints(trackId: String)
}

@Database(entities = [FieldRecord::class, TrackPoint::class], version = 1, exportSchema = true)
abstract class FieldDatabase : RoomDatabase() {
    abstract fun dao(): FieldDao

    companion object {
        fun create(context: Context): FieldDatabase =
            Room.databaseBuilder(context.applicationContext, FieldDatabase::class.java, "field.db").build()
    }
}

/** O Application fornece o repositório para serviços (rastro em segundo plano). */
interface FieldHost {
    val fieldRepository: FieldRepository
}
