package com.dxrkfuture.usbhuskplayer.streaming

import android.content.Context
import com.dxrkfuture.usbhuskplayer.R
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import com.dxrkfuture.usbhuskplayer.Utils.StreamSourceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

object StreamRepository {
    private val _sources = MutableStateFlow<List<StreamSourceEntity>>(emptyList())
    val sources: StateFlow<List<StreamSourceEntity>> = _sources.asStateFlow()

    suspend fun refresh(context: Context) = withContext(Dispatchers.IO) {
        val list = AppDatabase.getDatabase(context).streamSourceDao().getAll()
        _sources.value = list
    }

    suspend fun addOrUpdate(context: Context, entity: StreamSourceEntity): Long = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).streamSourceDao()
        val id = if (entity.id > 0L) {
            dao.update(entity)
            entity.id
        } else {
            dao.insert(entity)
        }
        _sources.value = dao.getAll()
        id
    }

    suspend fun delete(context: Context, id: Long) = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).streamSourceDao()
        dao.deleteById(id)
        _sources.value = dao.getAll()
    }

    suspend fun saveRadioBrowserStation(context: Context, station: RadioStationDto): Boolean =
        withContext(Dispatchers.IO) {
            val dao = AppDatabase.getDatabase(context).streamSourceDao()
            val existing = if (station.stationUuid.isNotBlank()) {
                dao.getByStationUuid(station.stationUuid)
            } else null

            if (existing != null) {
                dao.deleteById(existing.id)
                _sources.value = dao.getAll()
                false
            } else {
                dao.insert(
                    StreamSourceEntity(
                        type = StreamSourceType.RADIO.dbKey,
                        name = station.name.ifBlank {
                            AppLanguageManager.getString(context, R.string.streaming_type_radio)
                        },
                        url = station.streamUrl,
                        faviconUrl = station.favicon.takeIf { it.isNotBlank() },
                        codec = station.codec,
                        bitrate = station.bitrate,
                        country = station.country,
                        stationUuid = station.stationUuid.takeIf { it.isNotBlank() }
                    )
                )
                _sources.value = dao.getAll()
                true
            }
        }
}
