package com.dxrkfuture.alsaplayer.Utils

import android.content.Context
import androidx.room.*
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

@Entity(tableName = "audio_metadata")
data class AudioMetadataEntity(
    @PrimaryKey
    val path: String,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val genre: String? = null,
    val year: Int = 0,
    val track: Int = 0,
    val disc: Int = 0,
    val composer: String? = null,
    val comment: String? = null,
    @ColumnInfo(name = "album_artist")
    val albumArtist: String? = null,
    @ColumnInfo(name = "isrc")
    val isrc: String? = null,
    @ColumnInfo(name = "encoder")
    val encoder: String? = null,
    @ColumnInfo(name = "mood")
    val mood: String? = null,
    @ColumnInfo(name = "lyrics")
    val lyrics: String? = null,
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int,
    val format: String,
    val duration: Long,
    val bitRate: Long = 0,
    val codec: String? = null,
    val lastModified: Long,
    @ColumnInfo(name = "file_size")
    val fileSize: Long = 0,
    @ColumnInfo(name = "cover_path")  // Новое поле: путь к файлу обложки
    val coverPath: String? = null,
    @ColumnInfo(name = "cover_mime_type")
    val coverMimeType: String? = null,
    @ColumnInfo(name = "cover_width")
    val coverWidth: Int = 0,
    @ColumnInfo(name = "cover_height")
    val coverHeight: Int = 0,
    @ColumnInfo(name = "track_id", index = true)
    val trackId: Long = 0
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
    val deviceId: String,
    val musicFolder: String,
    val lastPlayedFile: String,
    val debug: Boolean = false,
    @ColumnInfo(name = "buffer_size") // Добавляем новое поле для размера буфера
    val bufferSize: Int = 1024 // Значение по умолчанию
)

@Entity(tableName = "playback_state")
data class PlaybackStateEntity(
    @PrimaryKey val id: Int = 0, // Всегда 0, чтобы была только одна запись
    val currentFilePath: String? = null,
    val playbackPosition: Long = 0, // Позиция в миллисекундах
    val isPlaying: Boolean = false,
    val lastUpdated: Long = System.currentTimeMillis()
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
    fun fromStringMap(map: Map<String, String>): String {
        return Gson().toJson(map)
    }

    @TypeConverter
    fun toStringMap(json: String): Map<String, String> {
        return Gson().fromJson(json, object : TypeToken<Map<String, String>>() {}.type)
    }

    @TypeConverter
    fun fromIntMap(map: Map<String, Int>): String {
        return Gson().toJson(map)
    }

    @TypeConverter
    fun toIntMap(json: String): Map<String, Int> {
        return Gson().fromJson(json, object : TypeToken<Map<String, Int>>() {}.type)
    }
}

@Dao
interface AudioMetadataDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(metadata: AudioMetadataEntity)

    @Query("SELECT * FROM audio_metadata WHERE path = :filePath")
    suspend fun getMetadata(filePath: String): AudioMetadataEntity?

    @Query("DELETE FROM audio_metadata WHERE path NOT IN (:validPaths)")
    suspend fun cleanupOrphanedEntries(validPaths: List<String>)

    @Query("SELECT * FROM audio_metadata ORDER BY title ASC")
    suspend fun getAllAudioFilesByName(): List<AudioMetadataEntity>

    @Query("SELECT DISTINCT artist FROM audio_metadata WHERE artist IS NOT NULL AND artist != ''")
    suspend fun getAllArtists(): List<String>

    @Query("SELECT DISTINCT album FROM audio_metadata WHERE album IS NOT NULL AND album != ''")
    suspend fun getAllAlbums(): List<String>

    @Query("SELECT * FROM audio_metadata WHERE artist = :artist ORDER BY title ASC")
    suspend fun getByArtist(artist: String): List<AudioMetadataEntity>

    @Query("SELECT * FROM audio_metadata WHERE album = :album ORDER BY title ASC")
    suspend fun getByAlbum(album: String): List<AudioMetadataEntity>

    @Query("""
        SELECT * FROM audio_metadata 
        WHERE title LIKE '%' || :query || '%'
           OR artist LIKE '%' || :query || '%'
           OR album LIKE '%' || :query || '%'
        ORDER BY 
        CASE WHEN :sort = 'NAME' THEN title END ASC,
        CASE WHEN :sort = 'ALBUM' THEN album END ASC,
        CASE WHEN :sort = 'ARTIST' THEN artist END ASC
    """)
    suspend fun search(query: String, sort: String): List<AudioMetadataEntity>

    // Добавляем новый метод для получения трека по ID
    @Query("SELECT * FROM audio_metadata WHERE path = :path")
    suspend fun getTrackById(path: String): AudioMetadataEntity?

    // Метод для обновления trackId
    @Query("UPDATE audio_metadata SET track_id = :trackId WHERE path = :path")
    suspend fun updateTrackId(path: String, trackId: Long)

    // Получение предыдущего трека в списке
    @Query("""
        SELECT * FROM audio_metadata 
        WHERE path != :currentPath 
        ORDER BY track_id ASC
        LIMIT 1
    """)
    suspend fun getPreviousTrack(currentPath: String): AudioMetadataEntity?

    // Получение следующего трека в списке
    @Query("""
        SELECT * FROM audio_metadata 
        WHERE path != :currentPath 
        ORDER BY track_id ASC
        LIMIT 1
    """)
    suspend fun getNextTrack(currentPath: String): AudioMetadataEntity?

    @Query("SELECT COUNT(*) FROM audio_metadata WHERE artist = :artist")
    suspend fun getTrackCountByArtist(artist: String): Int

    @Query("SELECT COUNT(*) FROM audio_metadata WHERE album = :album")
    suspend fun getTrackCountByAlbum(album: String): Int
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
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveState(state: PlaybackStateEntity)

    @Query("SELECT * FROM playback_state WHERE id = 0")
    suspend fun getState(): PlaybackStateEntity?
}

@Dao
interface ResampleSettingsDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSettings(settings: ResampleSettingsEntity)

    @Query("SELECT * FROM resample_settings WHERE id = 0")
    suspend fun getSettings(): ResampleSettingsEntity?
}

@Database(
    entities = [
        AudioMetadataEntity::class,
        LibraryStateEntity::class,
        MusicFolder::class,
        AppSettings::class,
        PlaybackStateEntity::class,
        ResampleSettingsEntity::class
    ],
    version = 12, // Увеличиваем версию базы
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

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "alsa_player_db"
                )
                    .fallbackToDestructiveMigration()
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}