package tv.lumen.feature.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import tv.lumen.core.datastore.MyArtist
import tv.lumen.core.datastore.MusicTaste
import tv.lumen.core.datastore.MyArtists
import tv.lumen.core.datastore.SettingsRepository
import tv.lumen.core.model.ChannelSummary
import tv.lumen.core.model.Page
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import tv.lumen.core.common.PagedState
import tv.lumen.core.common.Pager
import tv.lumen.core.designsystem.focus.FocusMemory
import tv.lumen.core.model.AppError
import tv.lumen.core.model.AppResult
import tv.lumen.core.model.SearchFilter
import tv.lumen.core.model.Video
import tv.lumen.core.model.SearchItem
import tv.lumen.core.model.getOrNull
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlin.random.Random
import tv.lumen.data.library.ContentFilter
import tv.lumen.data.library.LibraryRepository
import tv.lumen.data.library.VideoActions
import tv.lumen.data.youtube.YouTubeRepository
import javax.inject.Inject

/**
 * Общая логика поиска: строка, подсказки, фильтр, результаты с подгрузкой.
 * [SearchViewModel] — обычный поиск YouTube, [MusicViewModel] — поиск YouTube Music.
 */
abstract class BaseSearchViewModel(
    protected val youtube: YouTubeRepository,
    library: LibraryRepository,
    filter: ContentFilter,
    initialFilter: SearchFilter,
) : ViewModel() {

    val focusMemory = FocusMemory()
    val actions = VideoActions(library, viewModelScope)

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _submitted = MutableStateFlow<String?>(null)
    val submitted: StateFlow<String?> = _submitted.asStateFlow()

    private val _filter = MutableStateFlow(initialFilter)
    val filter: StateFlow<SearchFilter> = _filter.asStateFlow()

    private val _results = MutableStateFlow<PagedState<SearchItem>?>(null)

    /** Результаты после фильтров 6.4; подгрузка идёт по нефильтрованному списку. */
    val results: StateFlow<PagedState<SearchItem>?> = combine(_results, filter.rules) { r, rules ->
        r?.copy(items = r.items.filter(rules::allows))
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Сколько найденного скрыли фильтры 6.4 (чтобы пустой экран не выглядел как «ничего нет»). */
    val hiddenByFilters: StateFlow<Int> = combine(_results, filter.rules) { r, rules ->
        r?.let { it.items.size - it.items.count(rules::allows) } ?: 0
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    private var pager: Pager<SearchItem>? = null
    private var collectJob: Job? = null

    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    val suggestions: StateFlow<List<String>> = _query
        .debounce(300)
        .mapLatest { q -> if (q.isBlank() || q == _submitted.value) emptyList() else youtube.searchSuggestions(q).getOrNull().orEmpty().take(8) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun onQueryChange(value: String) {
        _query.value = value
    }

    fun submit(text: String = _query.value) {
        val q = text.trim()
        if (q.isEmpty()) return
        _query.value = q
        _submitted.value = q
        startSearch()
    }

    fun setFilter(filter: SearchFilter) {
        if (_filter.value == filter) return
        _filter.value = filter
        if (_submitted.value != null) startSearch()
    }

    fun loadMore() = pager?.loadMore()

    fun retry() = startSearch()

    private fun startSearch() {
        val q = _submitted.value ?: return
        val f = _filter.value
        focusMemory.reset()
        collectJob?.cancel()
        val p = Pager(viewModelScope, ::searchItemKey) { token -> youtube.search(q, f, token) }
        pager = p
        collectJob = viewModelScope.launch { p.state.collect { _results.value = it } }
        p.refresh()
    }

}

fun searchItemKey(item: SearchItem): String = when (item) {
            is SearchItem.VideoItem -> "v:" + item.video.id
            is SearchItem.ChannelItem -> "c:" + item.channel.id
            is SearchItem.PlaylistItem -> "p:" + item.playlist.id
}

@HiltViewModel
class SearchViewModel @Inject constructor(
    youtube: YouTubeRepository,
    library: LibraryRepository,
    filter: ContentFilter,
) : BaseSearchViewModel(youtube, library, filter, SearchFilter.ALL)

sealed interface MusicChartsState {
    data object Loading : MusicChartsState
    data class Content(val videos: List<Video>) : MusicChartsState
    data class Error(val error: AppError) : MusicChartsState
}

/**
 * «Музыка»: поиск YouTube Music и стартовый экран: язык музыки, плитки настроений и жанров, круглые
 * аватары исполнителей, под ними чарты региона (пока человек ничего не выбрал) или песни выбранного настроения.
 */
@HiltViewModel
class MusicViewModel @Inject constructor(
    youtube: YouTubeRepository,
    private val library: LibraryRepository,
    private val contentFilter: ContentFilter,
    settings: SettingsRepository,
    private val myArtists: MyArtists,
    private val taste: MusicTaste,
) : BaseSearchViewModel(youtube, library, contentFilter, SearchFilter.MUSIC_SONGS) {

    private val _charts = MutableStateFlow<MusicChartsState>(MusicChartsState.Loading)

    /** Чарты после фильтров 6.4. */
    val charts: StateFlow<MusicChartsState> = combine(_charts, contentFilter.rules) { c, rules ->
        if (c is MusicChartsState.Content) MusicChartsState.Content(rules.videos(c.videos)) else c
    }.stateIn(viewModelScope, SharingStarted.Eagerly, MusicChartsState.Loading)

    private val uiLanguage = MutableStateFlow("en")

    /** Язык музыки: по стране контента из настроек, пока страны нет — по языку интерфейса. */
    val lang: StateFlow<MusicLang> = combine(settings.flow { it.contentCountry to it.contentByRegion }, uiLanguage) { (country, byRegion), ui ->
        MusicBrowse.autoLang(if (byRegion) country else null, ui)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, MusicLang.EN)

    private val _mood = MutableStateFlow<Mood?>(null)

    /** Выбранное настроение; null — «Для вас» (чарты региона). */
    val mood: StateFlow<Mood?> = _mood.asStateFlow()

    private val moodRaw = MutableStateFlow(PagedState<Video>())
    private var moodPager: Pager<Video>? = null
    private var moodJob: Job? = null

    /** Песни настроения: без эфиров, Shorts и слишком коротких или длинных видео. */
    val moodSongs: StateFlow<PagedState<Video>> = combine(moodRaw, contentFilter.rules, _mood) { state, rules, mood ->
        state.copy(items = rules.videos(state.items).filter { !it.isLive && !it.isShort && (mood?.anyLength == true || it.durationSec in 90..900) })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, PagedState())

    /** Исполнители, которых добавил человек (круглые аватары). */
    val artists: StateFlow<List<MyArtist>> = myArtists.artists

    init {
        loadCharts()
        viewModelScope.launch { combine(_mood, lang) { m, l -> m to l }.collect { (m, l) -> showMood(m, l) } }
    }

    fun setUiLanguage(language: String) {
        uiLanguage.value = language
    }

    fun setMood(mood: Mood?) {
        _mood.value = if (_mood.value == mood) null else mood
    }

    private fun showMood(mood: Mood?, lang: MusicLang) {
        moodJob?.cancel()
        moodPager = null
        if (mood == null) return
        focusMemory.reset()
        val base = mood.terms.getValue(lang)
        val year = java.time.Year.now().value
        val fresh = when (lang) { MusicLang.RU -> "новинки"; MusicLang.TR, MusicLang.AZ -> "yeni"; MusicLang.EN -> "new" }
        // Первая страница — несколько запросов с годом и словом «новинки» разом, а не одно «самое популярное за всё время»;
        // следующие страницы — продолжение запроса с годом
        val main = "$base $year"
        val variants = listOf(main, "$base $fresh", "$base ${year - 1}")
        val p = Pager<Video>(viewModelScope, { it.id }) { token ->
            if (token != null) {
                when (val r = youtube.search(main, SearchFilter.VIDEOS, token)) {
                    is AppResult.Success -> AppResult.Success(Page(freshOrder(r.value.items.filterIsInstance<SearchItem.VideoItem>().map { it.video }), r.value.next))
                    is AppResult.Failure -> r
                }
            } else {
                val results = coroutineScope { variants.map { q -> async { youtube.search(q, SearchFilter.VIDEOS, null) } }.awaitAll() }
                val first = results.firstOrNull() as? AppResult.Success
                val videos = results.filterIsInstance<AppResult.Success<Page<SearchItem>>>()
                    .flatMap { it.value.items.filterIsInstance<SearchItem.VideoItem>().map { v -> v.video } }
                if (first == null && videos.isEmpty()) (results.first { it is AppResult.Failure } as AppResult.Failure)
                else AppResult.Success(Page(freshOrder(videos.distinctBy { it.id }), first?.value?.next))
            }
        }
        moodPager = p
        moodJob = viewModelScope.launch { p.state.collect { moodRaw.value = it } }
        p.refresh()
    }

    /**
     * Порядок песен настроения: свежее выше, но не только вчерашнее — выпуски старше трёх лет отсеиваются,
     * внутри остального выше то, что и новее, и слушают; случайная добавка делает порядок каждый раз другим.
     */
    private fun freshOrder(videos: List<Video>): List<Video> {
        val now = java.time.Instant.now()
        fun score(v: Video): Double {
            val ageDays = v.publishedAt?.let { java.time.Duration.between(it, now).toDays().toDouble() }?.coerceAtLeast(0.0) ?: 365.0
            val views = kotlin.math.ln((v.viewCount.coerceAtLeast(0) + 10).toDouble())
            return views / (1.0 + ageDays / 365.0) + Random.nextDouble() * 2.5
        }
        return videos.filter { v -> v.publishedAt?.let { java.time.Duration.between(it, now).toDays() <= 3 * 365 } != false }
            .sortedByDescending(::score)
    }

    fun loadMoreMood() = moodPager?.loadMore()

    fun retryMood() = showMood(_mood.value, lang.value)

    /** Подсказки в окне добавления артиста: каналы, найденные по введённому имени (до 3). */
    suspend fun findArtists(name: String): List<ChannelSummary> {
        val r = youtube.search(name, SearchFilter.CHANNELS, null) as? AppResult.Success ?: return emptyList()
        return r.value.items.filterIsInstance<SearchItem.ChannelItem>().map { it.channel }.take(3)
    }

    fun addArtist(artist: MyArtist) {
        viewModelScope.launch { myArtists.add(artist) }
    }

    fun removeArtist(artist: MyArtist) {
        viewModelScope.launch { myArtists.remove(artist) }
    }

    /** Артист без найденного канала: ищем его имя среди исполнителей «Музыки». */
    fun searchArtistByName(name: String) {
        setFilter(SearchFilter.MUSIC_ARTISTS)
        submit(name)
    }

    private var recsLoadedAt = 0L

    /** Заходим в «Музыку» снова: если рекомендации старше двух минут, собираем новые — каждый раз немного другие. */
    fun refreshRecsIfStale() {
        if (System.currentTimeMillis() - recsLoadedAt > RECS_TTL_MS && _charts.value !is MusicChartsState.Loading) loadCharts()
    }

    /** Засчитать включение песни из «Музыки»: понравившиеся исполнители остаются в рекомендациях. */
    fun recordPlay(video: Video) {
        val name = video.channelName ?: return
        viewModelScope.launch { taste.record(video.channelId ?: name, cleanArtist(name)) }
    }

    /**
     * Рекомендации, как в YouTube Music: песни исполнителей, которых добавил человек, и тех, чьи песни он слушает
     * (частые остаются всегда, остальные выбираются случайно), плюс немного нового по настроению. Пока вкуса нет —
     * хорошая музыка региона вперемешку. Порядок каждый раз другой.
     */
    fun loadCharts() {
        _charts.value = MusicChartsState.Loading
        viewModelScope.launch {
            val language = lang.value
            val seeds = pickSeeds()
            // Песен от исполнителя: от 4 до 14 в зависимости от веса; плюс немного нового по настроению
            val queries = ArrayList<Pair<String, Int>>()
            seeds.forEach { queries += it.name to (4 + it.weight.toInt()).coerceAtMost(14) }
            MusicBrowse.moods.shuffled().take(if (seeds.isEmpty()) 3 else 1).forEach { queries += it.terms.getValue(language) to 8 }
            val groups = coroutineScope {
                queries.map { (q, count) ->
                    async {
                        val r = youtube.search(q, SearchFilter.MUSIC_SONGS, null) as? AppResult.Success
                        r?.value?.items?.filterIsInstance<SearchItem.VideoItem>()?.map { it.video }
                            ?.filter { !it.isLive && !it.isShort && it.durationSec in 90..900 }
                            ?.shuffled()?.take(count).orEmpty()
                    }
                }.awaitAll()
            }.toMutableList()
            // Без вкуса или если поиск не дал песен — региональные хиты вперемешку
            if (seeds.isEmpty() || groups.all { it.isEmpty() }) {
                (youtube.musicTrending() as? AppResult.Success)?.value?.let { groups += it.shuffled().take(24) }
            }
            val mixed = interleave(groups).distinctBy { it.id }.take(60)
            recsLoadedAt = System.currentTimeMillis()
            _charts.value = if (mixed.isNotEmpty()) MusicChartsState.Content(mixed)
            else when (val r = youtube.musicTrending()) {
                is AppResult.Success -> MusicChartsState.Content(r.value.shuffled())
                is AppResult.Failure -> MusicChartsState.Error(r.error)
            }
        }
    }

    /** Исполнитель для рекомендаций и сколько песен брать: чем выше вес, тем чаще он выбирается и тем больше песен. */
    private data class Seed(val name: String, val weight: Float)

    /**
     * Исполнители выбираются случайно, но с учётом веса: любимые (много слушал, лайкал) попадают почти всегда и дают
     * больше песен, редко слушаемые — реже, а с отрицательным весом (дизлайки) не попадают вовсе.
     */
    private suspend fun pickSeeds(): List<Seed> {
        val now = System.currentTimeMillis()
        val weights = HashMap<String, Pair<String, Float>>()
        taste.entries.value.forEach { weights[it.key] = it.name to it.weight(now) }
        // Каналы вида «… - Topic» и VEVO из истории — слабый, но заметный сигнал (по +0,5 за песню)
        runCatching { library.history.first() }.getOrDefault(emptyList()).forEach { e ->
            val name = e.video.channelName ?: return@forEach
            if (!name.endsWith(" - Topic") && !name.endsWith("VEVO", ignoreCase = true)) return@forEach
            val key = e.video.channelId ?: name
            val old = weights[key]
            weights[key] = cleanArtist(name) to ((old?.second ?: 0f) + 0.5f)
        }
        // Добавленные вручную артисты — постоянный интерес: вес не ниже 3
        myArtists.artists.value.forEach { a ->
            val key = a.channelId ?: a.name
            val old = weights[key]
            weights[key] = a.name to maxOf(old?.second ?: 0f, 3f)
        }
        val pool = weights.values.filter { it.second > 0.3f }.map { Seed(it.first, it.second) }.toMutableList()
        val picked = ArrayList<Seed>()
        // Выбор без возврата, вероятность пропорциональна весу
        while (picked.size < 6 && pool.isNotEmpty()) {
            var r = Random.nextFloat() * pool.sumOf { it.weight.toDouble() }.toFloat()
            val chosen = pool.firstOrNull { r -= it.weight; r <= 0f } ?: pool.last()
            pool.remove(chosen)
            picked += chosen
        }
        return picked
    }

    private fun cleanArtist(channelName: String) = channelName.removeSuffix(" - Topic").removeSuffix("VEVO").trim()

    private fun <T> interleave(lists: List<List<T>>): List<T> {
        val out = ArrayList<T>()
        var i = 0
        while (lists.any { i < it.size }) {
            lists.shuffled().forEach { if (i < it.size) out += it[i] }
            i++
        }
        return out
    }

    private companion object {
        const val RECS_TTL_MS = 2 * 60 * 1000L
    }
}
