package tv.lumen.feature.watch

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import tv.lumen.core.common.ApplicationScope
import tv.lumen.core.common.PagedState
import tv.lumen.core.common.Pager
import tv.lumen.core.model.AppResult
import tv.lumen.core.model.Comment
import tv.lumen.core.model.Reaction
import tv.lumen.data.account.AccountActions
import tv.lumen.data.library.ProfileRepository
import tv.lumen.core.model.ChannelId
import tv.lumen.core.model.ChannelTab
import tv.lumen.core.model.PageToken
import tv.lumen.core.model.Video
import tv.lumen.core.model.getOrNull
import tv.lumen.data.library.LibraryRepository
import tv.lumen.data.youtube.YouTubeRepository
import tv.lumen.player.PlayerController
import tv.lumen.player.PlayerControllerFactory
import javax.inject.Inject

/** Лента Shorts: что показано, какой ролик играет, идёт ли загрузка. */
data class ShortsUiState(
    val items: List<Video> = emptyList(),
    val index: Int = 0,
    val loading: Boolean = true,
    /** Ничего не нашлось (нет сети или YouTube не отдал Shorts). */
    val empty: Boolean = false,
    /** Догружаются следующие ролики. */
    val loadingMore: Boolean = false,
) {
    val current: Video? get() = items.getOrNull(index)
}

/**
 * То, что экран Shorts берёт из плеера. Позиции воспроизведения здесь нет: она меняется дважды в секунду,
 * и экран перерисовывался бы целиком — на слабых ТВ это заметные рывки.
 */
data class ShortsPlayerUi(
    val busy: Boolean = true,
    val paused: Boolean = false,
    val firstFrame: Boolean = false,
    val likeCount: Long? = null,
    val channelAvatarUrl: String? = null,
    val isSubscribed: Boolean = false,
)

/**
 * Раздел «Shorts». Ролики берутся из вкладки Shorts каналов — там только настоящие вертикальные Shorts
 * (поиск YouTube их почти не отдаёт: в выдаче обычные видео с тегом #shorts). Каналы: ваши подписки,
 * каналы из истории и популярные каналы региона вперемешку. Каналы обходятся по кругу по [CHANNELS_PER_BATCH],
 * у каждого берутся несколько свежих роликов, следующая страница канала — в следующий круг.
 * Вверх/Вниз листают, ролик повторяется по кругу.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ShortsViewModel @Inject constructor(
    factory: PlayerControllerFactory,
    private val youtube: YouTubeRepository,
    private val library: LibraryRepository,
    private val profiles: ProfileRepository,
    private val accountActions: AccountActions,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    val controller: PlayerController = factory.createForShorts(viewModelScope)

    private val _state = MutableStateFlow(ShortsUiState())
    val state: StateFlow<ShortsUiState> = _state.asStateFlow()

    val player: StateFlow<ShortsPlayerUi> = controller.state.map { p ->
        val busy = p.isLoading || p.isBuffering
        ShortsPlayerUi(
            busy = busy,
            paused = !busy && !p.isPlaying && !p.playWhenReady,
            firstFrame = p.firstFrameRendered,
            likeCount = p.details?.likeCount?.takeIf { it >= 0 },
            channelAvatarUrl = p.details?.channelAvatarUrl,
            isSubscribed = p.isSubscribed,
        )
    }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.Eagerly, ShortsPlayerUi())

    /** Лайк или дизлайк текущего ролика в локальном профиле (со входом — и в аккаунте YouTube). */
    val reaction: StateFlow<Reaction?> = _state.map { it.current?.id }.distinctUntilChanged()
        // Сразу null: иначе до ответа базы на новом ролике горел бы лайк прошлого
        .flatMapLatest { id -> if (id == null) flowOf(null) else profiles.reaction(id).onStart { emit(null) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Каналы, которым поставили дизлайк: их ролики больше не попадают в ленту. */
    private val mutedChannels = HashSet<ChannelId>()

    /** Следующая страница Shorts канала — чтобы после лайка взять у него новые ролики, а не первую страницу заново. */
    private val nextPageOf = HashMap<ChannelId, PageToken?>()

    /** Очередь каналов: id и следующая страница его Shorts (null — первая). */
    private val queue = ArrayDeque<Pair<ChannelId, PageToken?>>()
    private val seen = HashSet<String>()
    /** Каналы, которые уже стояли в очереди: при пополнении берутся только новые. */
    private val usedChannels = HashSet<ChannelId>()
    private var loadingMore = false
    /** Нажали Вниз на последнем ролике: включить следующий, как только догрузится. */
    private var advanceWhenLoaded = false

    init {
        viewModelScope.launch { loadFirst() }
    }

    private suspend fun loadFirst() {
        if (queue.isEmpty()) enqueue(collectChannels())
        val items = ArrayList<Video>()
        var attempts = 0
        while (items.size < MIN_FIRST && attempts < MAX_FIRST_ATTEMPTS && queue.isNotEmpty()) {
            items += nextBatch()
            attempts++
        }
        _state.value = ShortsUiState(items = items, loading = false, empty = items.isEmpty())
        if (items.isNotEmpty()) {
            play(0)
            loadMore() // запас сразу, чтобы быстрое листание не упиралось в конец
        }
    }

    /** Повторить, если в первый раз ничего не загрузилось. */
    fun retry() {
        if (_state.value.items.isNotEmpty()) return
        _state.value = ShortsUiState()
        viewModelScope.launch { loadFirst() }
    }

    fun next() {
        val s = _state.value
        if (s.items.isEmpty()) return
        if (s.index < s.items.lastIndex) play(s.index + 1) else advanceWhenLoaded = true
        loadMore()
    }

    fun previous() {
        val s = _state.value
        if (s.index > 0) play(s.index - 1)
    }

    fun togglePlayPause() = controller.togglePlayPause()

    /** Экран снова виден (вернулись в раздел): продолжить ролик. */
    private var wasAway = false

    fun resume() {
        val video = _state.value.current ?: return
        if (wasAway) {
            // Вернулись в раздел: поверхность видео пересоздана, а плеер стоял на паузе — на слабых ТВ получался чёрный экран.
            // Включаем текущий ролик заново, он сразу показывает обложку и играет с начала.
            wasAway = false
            controller.load(video.id)
            watchStall(video.id)
        } else {
            controller.play()
        }
    }

    /** Ушли с раздела или свернули приложение. */
    fun leave() {
        wasAway = true
        controller.pause()
    }

    /** Ушли с экрана (другой раздел, приложение свёрнуто): ролик не должен звучать в фоне. */
    fun pause() = controller.pause()

    /**
     * Лайк: ещё ролики этого канала и похожих каналов встают сразу следом за текущим — как в YouTube, понравилось —
     * дальше похожее. Дизлайк: канал больше не показывается, его ролики впереди убираются. Повторное нажатие снимает отметку.
     */
    fun toggleReaction(value: Reaction) {
        val video = _state.value.current ?: return
        val before = reaction.value
        val next = if (before == value) null else value
        viewModelScope.launch { profiles.setReaction(video.id, next) }
        appScope.launch { accountActions.react(video.id, before, next) }
        val channel = video.channelId ?: return
        when (next) {
            Reaction.LIKE -> { mutedChannels.remove(channel); boostAfterLike(video, channel) }
            Reaction.DISLIKE -> muteChannel(channel)
            null -> if (before == Reaction.DISLIKE) mutedChannels.remove(channel)
        }
    }

    fun toggleSubscribe() = controller.toggleSubscribe()

    private fun boostAfterLike(video: Video, channel: ChannelId) {
        viewModelScope.launch {
            val related = (youtube.videoDetails(video.id) as? AppResult.Success)?.value?.related.orEmpty()
                .mapNotNull { it.channelId }.distinct().filter { it != channel && it !in mutedChannels }.shuffled().take(BOOST_RELATED_CHANNELS)
            related.forEach { usedChannels.add(it) }
            val lists = coroutineScope {
                (listOf(channel to nextPageOf[channel]) + related.map { it to null }).map { (id, page) ->
                    async {
                        val result = youtube.channelVideos(id, ChannelTab.SHORTS, page) as? AppResult.Success
                        nextPageOf[id] = result?.value?.next
                        result?.value?.items.orEmpty().filter { !it.isLive }.take(BOOST_PER_CHANNEL)
                    }
                }.awaitAll()
            }
            val boost = interleaveAll(lists).filter { seen.add(it.id) }
            if (boost.isEmpty()) return@launch
            val s = _state.value
            val at = (s.index + 1).coerceAtMost(s.items.size)
            _state.value = s.copy(items = s.items.subList(0, at) + boost + s.items.subList(at, s.items.size))
        }
    }

    private fun muteChannel(channel: ChannelId) {
        mutedChannels += channel
        val s = _state.value
        val ahead = s.items.drop(s.index + 1).filter { it.channelId != channel }
        _state.value = s.copy(items = s.items.take(s.index + 1) + ahead)
        loadMore()
    }

    private var commentsPager: Pager<Comment>? = null
    private val _comments = MutableStateFlow<PagedState<Comment>?>(null)
    val comments: StateFlow<PagedState<Comment>?> = _comments.asStateFlow()
    private var commentsJob: kotlinx.coroutines.Job? = null

    /** Комментарии текущего ролика; грузятся при открытии панели. */
    fun openComments() {
        val id = _state.value.current?.id ?: return
        closeComments()
        val pager = Pager<Comment>(viewModelScope, { it.id }) { token -> youtube.comments(id, token) }
        commentsPager = pager
        commentsJob = viewModelScope.launch { pager.state.collect { _comments.value = it } }
        pager.refresh()
    }

    fun loadMoreComments() = commentsPager?.loadMore()

    fun closeComments() {
        commentsJob?.cancel()
        commentsJob = null
        commentsPager = null
        _comments.value = null
    }

    private var stallJob: kotlinx.coroutines.Job? = null

    /** Если ролик не показал первый кадр за несколько секунд (на слабых ТВ видео иногда «залипает»), запускаем его заново. */
    private fun watchStall(videoId: String) {
        stallJob?.cancel()
        stallJob = viewModelScope.launch {
            repeat(STALL_RETRIES) {
                kotlinx.coroutines.delay(STALL_TIMEOUT_MS)
                val p = controller.state.value
                if (p.videoId != videoId || p.firstFrameRendered) return@launch
                controller.retry()
            }
        }
    }

    private var prefetchJob: kotlinx.coroutines.Job? = null

    private fun play(index: Int) {
        val video = _state.value.items.getOrNull(index) ?: return
        _state.value = _state.value.copy(index = index)
        controller.load(video.id)
        watchStall(video.id)
        // Два следующих ролика заранее, по одному (не отнимая процессор у текущего): данные лягут в кэш,
        // и пролистывание откроет их сразу
        val upcoming = _state.value.items.drop(index + 1).take(PREFETCH)
        prefetchJob?.cancel()
        prefetchJob = viewModelScope.launch {
            kotlinx.coroutines.delay(PREFETCH_DELAY_MS) // сначала пусть запустится текущий
            upcoming.forEach { controller.preload(it.id) }
        }
    }

    /** Догрузить, если до конца ленты осталось меньше [PRELOAD_BEFORE_END] роликов; повторяет, пока запас не наберётся. */
    private fun loadMore() {
        val s = _state.value
        if (loadingMore || s.items.isEmpty() || s.items.size - s.index > PRELOAD_BEFORE_END) return
        loadingMore = true
        _state.value = s.copy(loadingMore = true)
        viewModelScope.launch {
            // У части каналов Shorts нет: пробуем несколько раз, пока не найдутся ролики
            var more = emptyList<Video>()
            var attempts = 0
            while (more.isEmpty() && attempts < MAX_MORE_ATTEMPTS) {
                if (queue.size < CHANNELS_PER_BATCH) enqueue(moreChannels())
                if (queue.isEmpty()) break
                more = nextBatch()
                attempts++
            }
            val current = _state.value
            _state.value = current.copy(items = current.items + more, loadingMore = false)
            loadingMore = false
            if (more.isNotEmpty()) {
                if (advanceWhenLoaded && current.index == current.items.lastIndex) play(current.index + 1)
                advanceWhenLoaded = false
                loadMore()
            } else {
                advanceWhenLoaded = false
            }
        }
    }

    private fun enqueue(channels: List<ChannelId>) {
        channels.filter { usedChannels.add(it) }.forEach { queue.addLast(it to null) }
    }

    /** Новые каналы, когда очередь кончается: авторы похожих роликов и популярные каналы региона. */
    private suspend fun moreChannels(): List<ChannelId> {
        val s = _state.value
        val recent = s.items.subList(maxOf(0, s.index - RELATED_SOURCES + 1), minOf(s.items.size, s.index + 1))
        val related = recent.flatMap { video ->
            (youtube.videoDetails(video.id) as? AppResult.Success)?.value?.related.orEmpty().mapNotNull { it.channelId }
        }
        val regional = youtube.regionalPopular().getOrNull().orEmpty().mapNotNull { it.channelId }
        return (related.shuffled() + regional.shuffled()).distinct().filter { it !in usedChannels }
    }

    /** Подписки и каналы из истории вперемешку с популярными каналами региона, без повторов. */
    private suspend fun collectChannels(): List<ChannelId> {
        val subscriptions = library.subscriptions.first().map { it.id }.shuffled()
        val history = library.history.first()
        // Каналы понравившихся роликов (лайки здесь и в обычном плеере) — в начало: они влияют на ленту сильнее всего
        val liked = profiles.likedVideoIds().first().toSet()
        val likedChannels = history.filter { it.video.id in liked }.mapNotNull { it.video.channelId }.distinct().shuffled()
        val disliked = profiles.dislikedVideoIds.first()
        mutedChannels += history.filter { it.video.id in disliked }.mapNotNull { it.video.channelId }.filter { it !in likedChannels }
        val watched = likedChannels + history.mapNotNull { it.video.channelId }.distinct().take(MAX_HISTORY_CHANNELS).shuffled()
        val regional = youtube.regionalPopular().getOrNull().orEmpty().mapNotNull { it.channelId }.distinct().shuffled()
        return interleaveAll(listOf((likedChannels + subscriptions + watched).distinct(), regional)).distinct().filter { it !in mutedChannels }
    }

    /** Следующие [CHANNELS_PER_BATCH] каналов из очереди; у кого есть ещё страницы — снова в конец очереди. */
    private suspend fun nextBatch(): List<Video> {
        val picked = List(minOf(CHANNELS_PER_BATCH, queue.size)) { queue.removeFirst() }
        val limiter = Semaphore(PARALLEL)
        val lists = coroutineScope {
            picked.map { (channelId, page) ->
                async {
                    limiter.withPermit {
                        val result = youtube.channelVideos(channelId, ChannelTab.SHORTS, page) as? AppResult.Success
                        nextPageOf[channelId] = result?.value?.next
                        result?.value?.next?.let { queue.addLast(channelId to it) }
                        result?.value?.items.orEmpty().filter { !it.isLive && it.channelId !in mutedChannels }.take(PER_CHANNEL)
                    }
                }
            }.awaitAll()
        }
        return interleaveAll(lists).filter { seen.add(it.id) }
    }

    private fun <T> interleaveAll(lists: List<List<T>>): List<T> {
        val out = ArrayList<T>()
        val max = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until max) lists.forEach { list -> list.getOrNull(i)?.let(out::add) }
        return out
    }

    override fun onCleared() {
        controller.release()
    }

    private companion object {
        const val PRELOAD_BEFORE_END = 12
        const val PREFETCH = 2
        const val PREFETCH_DELAY_MS = 1_500L
        const val STALL_TIMEOUT_MS = 7_000L
        const val STALL_RETRIES = 2
        const val MAX_MORE_ATTEMPTS = 3
        const val RELATED_SOURCES = 3
        const val MIN_FIRST = 8
        const val MAX_FIRST_ATTEMPTS = 4
        const val CHANNELS_PER_BATCH = 6
        const val PER_CHANNEL = 4
        const val PARALLEL = 4
        const val MAX_HISTORY_CHANNELS = 10
        const val BOOST_RELATED_CHANNELS = 2
        const val BOOST_PER_CHANNEL = 3
    }
}
