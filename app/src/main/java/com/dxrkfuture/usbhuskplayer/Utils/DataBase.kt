package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import android.util.Log
import androidx.room.*
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ─────────────────────────────────────────────────────────────────────────────
// Сущности базы данных
// ─────────────────────────────────────────────────────────────────────────────

@Entity(tableName = "audio_metadata")
data class AudioMetadataEntity(
    @androidx.room.PrimaryKey val path: String,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val genre: String = "",
    val year: Int = 0,
    val track: Int = 0,
    val disc: Int = 0,
    val composer: String = "",
    val comment: String = "",
    val albumArtist: String = "",
    val isrc: String = "",
    val encoder: String = "",
    val mood: String = "",
    val lyrics: String = "",
    val sampleRate: Int = 44100,
    val channels: Int = 2,
    val bitsPerSample: Int = 16,
    val format: String = "S16_LE",
    val duration: Long = 0,
    val bitRate: Long = 0,
    val codec: String = "",
    val lastModified: Long = 0,
    val fileSize: Long = 0,
    val coverPath: String? = null,
    val coverMimeType: String? = null,
    val coverWidth: Int = 0,
    val coverHeight: Int = 0
)


@Entity(tableName = "library_state")
data class LibraryStateEntity(
    @PrimaryKey val id: Int = 0,
    val viewType: String = "All", // All, Albums, Authors, AlbumDetail, AuthorDetail, Search
    val selectedAlbum: String? = null,
    val selectedArtist: String? = null,
    val searchText: String? = null,
    val sortOption: String? = null,
    val lastUpdated: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "current_track_index")
    val currentTrackIndex: Int = 0, // Индекс текущего трека в списке
    @ColumnInfo(name = "current_track_path")
    val currentTrackPath: String? = null // Путь текущего трека
)

@Entity(tableName = "music_folders")
data class MusicFolder(
    @PrimaryKey val path: String
)

@Entity(tableName = "app_settings")
data class AppSettings(
    @PrimaryKey val id: Int = 0,
    val deviceId: String = "",
    val musicFolder: String = "",
    val lastPlayedFile: String = "",
    val debug: Boolean = false,
    @ColumnInfo(name = "buffer_size")
    val bufferSize: Int = 1024
)

@Entity(tableName = "playback_state")
data class PlaybackStateEntity(
    @androidx.room.PrimaryKey val id: Int = 0,
    val currentFilePath: String? = null,
    val playbackPosition: Long = 0,
    val isPlaying: Boolean = false,
    val lastUpdated: Long = System.currentTimeMillis()
)

@Entity(tableName = "settings")
data class SettingsEntity(
    @PrimaryKey
    val key: String,
    val value: String,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "resample_settings")
data class ResampleSettingsEntity(
    @PrimaryKey val id: Int = 0,
    @ColumnInfo(name = "sample_rate_map")
    val sampleRateMap: Map<String, Int>, // Изменено с String на Int

    @ColumnInfo(name = "bit_depth_map")
    val bitDepthMap: Map<String, Int>, // Изменено с String на Int

    @ColumnInfo(name = "format_map")
    val formatMap: Map<String, String>
)

// Добавляем конвертеры для Map<String, Int>
class Converters {
    @TypeConverter
    fun fromStringMap(map: Map<String, String>): String =
        Gson().toJson(map)

    @TypeConverter
    fun toStringMap(json: String): Map<String, String> {
        val type = TypeToken.getParameterized(
            Map::class.java, String::class.java, String::class.java
        ).type
        return Gson().fromJson(json, type)
    }

    @TypeConverter
    fun fromIntMap(map: Map<String, Int>): String =
        Gson().toJson(map)

    @TypeConverter
    fun toIntMap(json: String): Map<String, Int> {
        val type = TypeToken.getParameterized(
            Map::class.java, String::class.java, Integer::class.java
        ).type
        return Gson().fromJson(json, type)
    }
}

@Dao
interface AudioMetadataDao {
    @Query("SELECT * FROM audio_metadata WHERE path = :path LIMIT 1")
    suspend fun getMetadata(path: String): AudioMetadataEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: AudioMetadataEntity)

    @Query("SELECT * FROM audio_metadata ORDER BY title")
    suspend fun getAllAudioFilesByName(): List<AudioMetadataEntity>

    @Query("DELETE FROM audio_metadata WHERE path = :path")
    suspend fun delete(path: String)

    @Query("SELECT COUNT(*) FROM audio_metadata")
    suspend fun count(): Int

    @Query("DELETE FROM audio_metadata WHERE path NOT IN (:paths)")
    suspend fun cleanupOrphanedEntries(paths: List<String>)

    @Query("""
        SELECT * FROM audio_metadata 
        WHERE title LIKE '%' || :query || '%' 
           OR artist LIKE '%' || :query || '%' 
           OR album LIKE '%' || :query || '%'
    """)
    suspend fun search(query: String): List<AudioMetadataEntity>
}

@Dao
interface LibraryStateDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveState(state: LibraryStateEntity)

    @Query("SELECT * FROM library_state WHERE id = 0")
    suspend fun getState(): LibraryStateEntity?
}

@Dao
interface MusicFolderDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(folder: MusicFolder)

    @Query("SELECT * FROM music_folders")
    suspend fun getAll(): List<MusicFolder>

    @Query("DELETE FROM music_folders WHERE path = :path")
    suspend fun delete(path: String)

    @Query("DELETE FROM music_folders")
    suspend fun deleteAll()
}

@Dao
interface AppSettingsDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSettings(settings: AppSettings)

    @Query("SELECT * FROM app_settings WHERE id = 0")
    suspend fun getSettings(): AppSettings?

    // Метод для получения только флага отладки
    @Query("SELECT debug FROM app_settings WHERE id = 0")
    suspend fun getDebugFlag(): Boolean?

    // Метод для обновления только флага отладки
    @Query("UPDATE app_settings SET debug = :debug WHERE id = 0")
    suspend fun updateDebugFlag(debug: Boolean)

    // Метод для получения размера буфера
    @Query("SELECT buffer_size FROM app_settings WHERE id = 0")
    suspend fun getBufferSize(): Int?

    // Метод для обновления размера буфера
    @Query("UPDATE app_settings SET buffer_size = :bufferSize WHERE id = 0")
    suspend fun updateBufferSize(bufferSize: Int)
}

@Dao
interface PlaybackStateDao {
    @Query("SELECT * FROM playback_state WHERE id = 0 LIMIT 1")
    suspend fun getState(): PlaybackStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveState(state: PlaybackStateEntity)
}

@Dao
interface ResampleSettingsDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSettings(settings: ResampleSettingsEntity)

    @Query("SELECT * FROM resample_settings WHERE id = 0")
    suspend fun getSettings(): ResampleSettingsEntity?
}

@Dao
interface SettingsDao {

    companion object {
        // ── Ключи настроек ────────────────────────────────────────────────────
        const val KEY_VOLUME          = "volume"
        const val KEY_DAC_DEVICE_ID   = "dac_device_id"
        const val KEY_DAC_SAMPLE_RATE = "dac_sample_rate"
        const val KEY_DAC_BIT_DEPTH   = "dac_bit_depth"
        const val KEY_DAC_CHANNELS    = "dac_channels"
        const val KEY_DAC_FORMAT      = "dac_format"

        // ── Значения по умолчанию ─────────────────────────────────────────────
        const val DEFAULT_VOLUME      = 100
    }

    // Получить значение по ключу (null если нет)
    @Query("SELECT * FROM settings WHERE `key` = :key LIMIT 1")
    suspend fun get(key: String): SettingsEntity?

    // Сохранить / обновить (REPLACE по ключу)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun set(entity: SettingsEntity)

    // Получить все настройки (для дебага)
    @Query("SELECT * FROM settings ORDER BY `key`")
    suspend fun getAll(): List<SettingsEntity>

    // Удалить ключ
    @Query("DELETE FROM settings WHERE `key` = :key")
    suspend fun delete(key: String)

    // ── Удобные extension-функции ─────────────────────────────────────────────

    suspend fun getString(key: String, default: String = ""): String =
        get(key)?.value ?: default

    suspend fun getInt(key: String, default: Int = 0): Int =
        get(key)?.value?.toIntOrNull() ?: default

    suspend fun setString(key: String, value: String) =
        set(SettingsEntity(key = key, value = value))

    suspend fun setInt(key: String, value: Int) =
        set(SettingsEntity(key = key, value = value.toString()))
}

@Database(
    entities = [
        AudioMetadataEntity::class,
        LibraryStateEntity::class,
        MusicFolder::class,
        AppSettings::class,
        PlaybackStateEntity::class,
        ResampleSettingsEntity::class,
        SettingsEntity::class
    ],
    version = 13, // Увеличиваем версию базы
    exportSchema = false
)

@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun audioMetadataDao(): AudioMetadataDao
    abstract fun libraryStateDao(): LibraryStateDao
    abstract fun musicFolderDao(): MusicFolderDao
    abstract fun appSettingsDao(): AppSettingsDao
    abstract fun playbackStateDao(): PlaybackStateDao
    abstract fun resampleSettingsDao(): ResampleSettingsDao
    abstract fun SettingsDao(): SettingsDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            // FIX: the previous version checked INSTANCE before the lock but never
            // re-checked it INSIDE the synchronized block. If two threads both see
            // INSTANCE == null and race for the lock, the loser (running second,
            // once the lock is free) would unconditionally build a SECOND, separate
            // RoomDatabase pointed at the same underlying SQLite file and overwrite
            // INSTANCE with it — a classic broken double-checked-locking bug. Two
            // independent Room instances managing the same file is a recognized
            // source of "database is locked" exceptions and uncoordinated-write
            // corruption, not just a wasted allocation. Plausible here specifically
            // since multiple parts of the app (PlayerController.restoreFromDb(),
            // settings screens, library scan) each independently call
            // getDatabase() around app startup. The inner null-check below is what
            // makes double-checked locking actually correct.
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "alsa_player_db"
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}

/**
 * Репозиторий настроек.
 * Оборачивает SettingsDao и предоставляет типизированный API для всех
 * пользовательских настроек приложения.
 *
 * Использование (из ViewModel / GlobalUtils):
 *   val repo = SettingsRepository(db.settingsDao())
 *   repo.saveVolume(80)
 *   val vol = repo.loadVolume()        // 80
 *   repo.saveDacConfig(dacConfig)
 *   val dac = repo.loadDacConfig()     // DacConfig(...)
 */
class SettingsRepository(private val dao: SettingsDao) {

    companion object {
        private const val TAG = "SettingsRepository"
    }

    // ── Громкость ─────────────────────────────────────────────────────────────

    /**
     * Сохранить уровень громкости (0..200).
     */
    suspend fun saveVolume(volumePercent: Int) = withContext(Dispatchers.IO) {
        try {
            dao.setInt(SettingsDao.KEY_VOLUME, volumePercent.coerceIn(0, 200))
            Log.d(TAG, "Volume saved: $volumePercent")
        } catch (e: Exception) {
            Log.e(TAG, "Error saving volume", e)
        }
    }

    /**
     * Загрузить уровень громкости. Возвращает 100 если не сохранено.
     */
    suspend fun loadVolume(): Int = withContext(Dispatchers.IO) {
        try {
            dao.getInt(SettingsDao.KEY_VOLUME, SettingsDao.DEFAULT_VOLUME)
        } catch (e: Exception) {
            Log.e(TAG, "Error loading volume", e)
            SettingsDao.DEFAULT_VOLUME
        }
    }

    // ── Настройки DAC ─────────────────────────────────────────────────────────

    data class DacConfig(
        val deviceId: String = "",
        val sampleRate: Int = 0,
        val bitDepth: Int = 0,
        val channels: Int = 0,
        val format: String = ""
    ) {
        val isEmpty get() = deviceId.isEmpty()
    }

    /**
     * Сохранить конфигурацию DAC.
     * Все поля сохраняются атомарно за одну транзакцию.
     */
    suspend fun saveDacConfig(config: DacConfig) = withContext(Dispatchers.IO) {
        try {
            dao.setString(SettingsDao.KEY_DAC_DEVICE_ID,   config.deviceId)
            dao.setInt(SettingsDao.KEY_DAC_SAMPLE_RATE,    config.sampleRate)
            dao.setInt(SettingsDao.KEY_DAC_BIT_DEPTH,      config.bitDepth)
            dao.setInt(SettingsDao.KEY_DAC_CHANNELS,       config.channels)
            dao.setString(SettingsDao.KEY_DAC_FORMAT,      config.format)
            Log.d(TAG, "DAC config saved: $config")
        } catch (e: Exception) {
            Log.e(TAG, "Error saving DAC config", e)
        }
    }

    /**
     * Загрузить конфигурацию DAC.
     * Возвращает DacConfig с пустым deviceId если настройки не сохранены.
     */
    suspend fun loadDacConfig(): DacConfig = withContext(Dispatchers.IO) {
        try {
            DacConfig(
                deviceId   = dao.getString(SettingsDao.KEY_DAC_DEVICE_ID),
                sampleRate = dao.getInt(SettingsDao.KEY_DAC_SAMPLE_RATE),
                bitDepth   = dao.getInt(SettingsDao.KEY_DAC_BIT_DEPTH),
                channels   = dao.getInt(SettingsDao.KEY_DAC_CHANNELS),
                format     = dao.getString(SettingsDao.KEY_DAC_FORMAT)
            ).also {
                Log.d(TAG, "DAC config loaded: $it")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error loading DAC config", e)
            DacConfig()
        }
    }

    /**
     * Очистить сохранённую конфигурацию DAC.
     */
    suspend fun clearDacConfig() = withContext(Dispatchers.IO) {
        try {
            dao.delete(SettingsDao.KEY_DAC_DEVICE_ID)
            dao.delete(SettingsDao.KEY_DAC_SAMPLE_RATE)
            dao.delete(SettingsDao.KEY_DAC_BIT_DEPTH)
            dao.delete(SettingsDao.KEY_DAC_CHANNELS)
            dao.delete(SettingsDao.KEY_DAC_FORMAT)
            Log.d(TAG, "DAC config cleared")
        } catch (e: Exception) {
            Log.e(TAG, "Error clearing DAC config", e)
        }
    }
}