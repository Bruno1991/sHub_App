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
import kotlinx.coroutines.flow.Flow

/**
 * Registro criado em campo. Apenas acrescentado (nunca editado depois de enviado) → sincronização sem conflito.
 * [type]: "anomaly" (anomalia em ativo) ou "photo" (metadados de foto do sFoto).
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

@Dao
interface FieldDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(r: FieldRecord)

    @Query("SELECT * FROM field_record ORDER BY createdAt DESC")
    fun observeRecords(): Flow<List<FieldRecord>>

    @Query("SELECT * FROM field_record WHERE sentAt IS NULL ORDER BY createdAt LIMIT :limit")
    suspend fun unsent(limit: Int): List<FieldRecord>

    @Query("SELECT count(*) FROM field_record WHERE sentAt IS NULL")
    fun observeUnsentCount(): Flow<Int>

    @Query("UPDATE field_record SET sentAt = :at WHERE uuid IN (:uuids)")
    suspend fun markSent(uuids: List<String>, at: Long)
}

@Database(entities = [FieldRecord::class], version = 1, exportSchema = true)
abstract class FieldDatabase : RoomDatabase() {
    abstract fun dao(): FieldDao

    companion object {
        fun create(context: Context): FieldDatabase =
            Room.databaseBuilder(context.applicationContext, FieldDatabase::class.java, "field.db").build()
    }
}

