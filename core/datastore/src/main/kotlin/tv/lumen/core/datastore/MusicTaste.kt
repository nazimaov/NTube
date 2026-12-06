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

private val Context.tasteStore: DataStore<Preferences> by preferencesDataStore(name = "music_taste")

/**
 * Исполнитель в «вкусе»: [score] растёт от включений (+1) и лайков (+5), падает от дизлайков (−5) и со временем
 * (вес вдвое меньше каждые 30 дней без прослушивания). Без [score] (старые записи) берётся [plays].
 */
@Serializable
data class TasteEntry(val key: String, val name: String, val plays: Int = 1, val lastAt: Long = 0, val score: Float? = null) {
    /** Текущий вес с учётом давности: чем дольше не слушал, тем меньше. */
    fun weight(now: Long = System.currentTimeMillis()): Float {
        val days = ((now - lastAt) / DAY_MS).coerceAtLeast(0f)
        return (score ?: plays.toFloat()) * 0.5f.pow(days / HALF_LIFE_DAYS)
    }
}

private const val DAY_MS = 86_400_000f
private const val HALF_LIFE_DAYS = 30f
private fun Float.pow(x: Float) = Math.pow(this.toDouble(), x.toDouble()).toFloat()

/**
 * Вкус в музыке на устройстве: какие исполнители включались из «Музыки» и как часто.
 * По этому строятся рекомендации; в YouTube ничего не отправляется.
 */
@Singleton
class MusicTaste @Inject constructor(
    @ApplicationContext context: Context,
    @ApplicationScope scope: CoroutineScope,
) {
    private val store = context.tasteStore
    private val json = Json { ignoreUnknownKeys = true }

    val entries: StateFlow<List<TasteEntry>> = store.data
        .map { p -> decode(p[ENTRIES]) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Засчитать одно включение исполнителя: [key] — id канала, а если его нет — имя. */
    suspend fun record(key: String, name: String) = change(key, name, PLAY, onlyKnown = false)

    /**
     * Лайк (+5) или дизлайк (−5) песни. Чтобы обычные видео не попадали в музыку, учитывается только
     * исполнитель, которого уже слушали или который выглядит музыкальным ([looksMusical]).
     */
    suspend fun react(key: String, name: String, like: Boolean, looksMusical: Boolean) =
        change(key, name, if (like) LIKE else -LIKE, onlyKnown = !looksMusical)

    /** Лайк сняли: вернуть вес. */
    suspend fun undoReact(key: String, wasLike: Boolean) = change(key, null, if (wasLike) -LIKE else LIKE, onlyKnown = true)

    private suspend fun change(key: String, name: String?, delta: Float, onlyKnown: Boolean, now: Long = System.currentTimeMillis()) {
        store.edit { p ->
            val list = decode(p[ENTRIES])
            val old = list.firstOrNull { it.key == key }
            if (old == null && (onlyKnown || name == null)) return@edit
            // Прежний вес переносим как есть (с учётом давности) и прибавляем изменение
            val base = old?.weight(now) ?: 0f
            val entry = TasteEntry(key, old?.name ?: name!!, (old?.plays ?: 0) + if (delta == PLAY) 1 else 0, now, (base + delta).coerceIn(-20f, 100f))
            val updated = list.filterNot { it.key == key } + entry
            p[ENTRIES] = json.encodeToString(updated.sortedByDescending { it.lastAt }.take(MAX))
        }
    }

    private fun decode(text: String?): List<TasteEntry> =
        if (text.isNullOrBlank()) emptyList() else runCatching { json.decodeFromString<List<TasteEntry>>(text) }.getOrDefault(emptyList())

    private companion object {
        const val MAX = 150
        const val PLAY = 1f
        const val LIKE = 5f
        val ENTRIES = stringPreferencesKey("entries")
    }
}
