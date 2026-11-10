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
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Registro criado em campo. Apenas acrescentado (nunca editado depois de enviado) → sincronização sem conflito.
 * [type]: "anomaly" (anomalia em ativo), "point" (ponto livre), "route_visit" (situação de UC na rota).
 */
@Entity(tableName = "field_record", indices = [Index("sentAt"), Index("type")])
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
    val sentAt: Long? = null,
)

enum class VisitStatus(val label: String) { READ("Lida"), ABSENT("Ausente"), ISSUE("Ocorrência"), SKIPPED("Pulada") }

/**
 * Situação de cada UC na rota (última marcação vale). Chave pelo CDC (estável entre versões do pacote;
 * o id interno da UC muda a cada geração da base).
 */
@Entity(tableName = "route_visit", primaryKeys = ["livro", "rota", "cdc"])
data class RouteVisit(
    val livro: String,
    val rota: String,
    val cdc: String,
    val status: VisitStatus,
    val note: String,
    val at: Long,
    val lat: Double?,
    val lon: Double?,
)

@Dao
interface FieldDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(r: FieldRecord)

    @Query("SELECT * FROM field_record WHERE type != 'route_visit' ORDER BY createdAt DESC")
    fun observeRecords(): Flow<List<FieldRecord>>

    @Query("SELECT * FROM field_record WHERE sentAt IS NULL ORDER BY createdAt LIMIT :limit")
    suspend fun unsent(limit: Int): List<FieldRecord>

    @Query("SELECT count(*) FROM field_record WHERE sentAt IS NULL")
    fun observeUnsentCount(): Flow<Int>

    @Query("UPDATE field_record SET sentAt = :at WHERE uuid IN (:uuids)")
    suspend fun markSent(uuids: List<String>, at: Long)

    @Upsert
    suspend fun upsertVisit(v: RouteVisit)

    @Query("DELETE FROM route_visit WHERE livro = :livro AND rota = :rota AND cdc = :cdc")
    suspend fun clearVisit(livro: String, rota: String, cdc: String)

    @Query("SELECT * FROM route_visit WHERE livro = :livro AND rota = :rota")
    fun observeVisits(livro: String, rota: String): Flow<List<RouteVisit>>

    @Query("SELECT livro, rota, count(*) AS done FROM route_visit GROUP BY livro, rota")
    fun observeProgress(): Flow<List<RouteProgress>>

    @Query("DELETE FROM route_visit WHERE livro = :livro AND rota = :rota")
    suspend fun resetRoute(livro: String, rota: String)
}

/** UCs já marcadas por rota (para a lista de rotas). */
data class RouteProgress(val livro: String, val rota: String, val done: Int)

@Database(entities = [FieldRecord::class, RouteVisit::class], version = 1, exportSchema = true)
@androidx.room.TypeConverters(Converters::class)
abstract class FieldDatabase : RoomDatabase() {
    abstract fun dao(): FieldDao

    companion object {
        fun create(context: Context): FieldDatabase =
            Room.databaseBuilder(context.applicationContext, FieldDatabase::class.java, "field.db").build()
    }
}

class Converters {
    @androidx.room.TypeConverter fun fromStatus(s: VisitStatus) = s.name
    @androidx.room.TypeConverter fun toStatus(s: String) = VisitStatus.valueOf(s)
}
