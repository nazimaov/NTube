package tv.lumen.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tv.lumen.core.common.ApplicationScope
import javax.inject.Inject
import javax.inject.Singleton

private val Context.artistsStore: DataStore<Preferences> by preferencesDataStore(name = "my_artists")

/** Артист, которого человек добавил в «Музыке». Если канал не нашёлся, [channelId] пуст и сохранено только имя. */
@Serializable
data class MyArtist(val name: String, val channelId: String? = null, val avatarUrl: String? = null)

/** Свои исполнители «Музыки» на устройстве; в YouTube ничего не отправляется. */
@Singleton
class MyArtists @Inject constructor(
    @ApplicationContext context: Context,
    @ApplicationScope scope: CoroutineScope,
) {
    private val store = context.artistsStore
    private val json = Json { ignoreUnknownKeys = true }

    val artists: StateFlow<List<MyArtist>> = store.data
        .map { p -> decode(p[ARTISTS]) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    suspend fun add(artist: MyArtist) = update { list ->
        if (list.any { same(it, artist) }) list else list + artist
    }

    suspend fun remove(artist: MyArtist) = update { list -> list.filterNot { same(it, artist) } }

    private fun same(a: MyArtist, b: MyArtist) =
        if (a.channelId != null && b.channelId != null) a.channelId == b.channelId else a.name.equals(b.name, ignoreCase = true)

    private suspend fun update(change: (List<MyArtist>) -> List<MyArtist>) {
        store.edit { p -> p[ARTISTS] = json.encodeToString(change(decode(p[ARTISTS]))) }
    }

    private fun decode(text: String?): List<MyArtist> =
        if (text.isNullOrBlank()) emptyList() else runCatching { json.decodeFromString<List<MyArtist>>(text) }.getOrDefault(emptyList())

    private companion object {
        val ARTISTS = stringPreferencesKey("artists")
    }
}
