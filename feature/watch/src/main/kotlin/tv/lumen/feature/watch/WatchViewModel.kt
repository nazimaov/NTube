package tv.lumen.feature.watch

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import tv.lumen.data.library.Recommendations
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import tv.lumen.core.model.Video
import tv.lumen.data.library.LibraryRepository
import tv.lumen.core.model.Reaction
import tv.lumen.core.common.ApplicationScope
import tv.lumen.data.account.AccountActions
import kotlinx.coroutines.CoroutineScope
import tv.lumen.data.library.ProfileRepository
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.sample
import tv.lumen.player.PlayerController
import tv.lumen.player.PlayerControllerFactory
import tv.lumen.player.PlayerState
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import tv.lumen.core.common.PagedState
import tv.lumen.core.common.Pager
import tv.lumen.core.datastore.SettingsRepository
import tv.lumen.core.model.Comment
import tv.lumen.data.ryd.DislikeRepository
import tv.lumen.data.youtube.YouTubeRepository
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import tv.lumen.core.model.AppError
import tv.lumen.core.model.AppResult
import tv.lumen.core.model.getOrNull
import tv.lumen.data.updater.UpdateManager

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class WatchViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    factory: PlayerControllerFactory,
    private val updates: UpdateManager,
    private val dislikeRepository: DislikeRepository,
    private val profiles: ProfileRepository,
    private val youtube: YouTubeRepository,
    private val library: LibraryRepository,
    private val musicTaste: tv.lumen.core.datastore.MusicTaste,
    private val accountActions: AccountActions,
    private val watchReporter: tv.lumen.data.account.WatchReporter,
    @ApplicationScope private val appScope: CoroutineScope,
    settings: SettingsRepository,
) : ViewModel() {

    val controller: PlayerController = factory.create(viewModelScope)

    /** Автоподстройка частоты кадров (SPEC 5.6) — читается экраном. */
    val matchFrameRate: StateFlow<Boolean> = settings.flow { it.matchFrameRate }
        .stateIn(viewModelScope, SharingStarted.Eagerly, settings.current.value.matchFrameRate)

    /** «≈ дизлайки» (SPEC 6.3); null — мод выключен или сервер недоступен. */
    val dislikes: StateFlow<Long?> = combine(controller.state.map { it.details?.video?.id }.distinctUntilChanged(), settings.flow { it.rydEnabled }) { id, on -> id to on }
        .mapLatest { (id, on) -> if (id != null && on) dislikeRepository.dislikes(id) else null }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Отметка текущего локального профиля; в YouTube не отправляется (нет входа в аккаунт). */
    val reaction: StateFlow<Reaction?> = controller.state.map { it.details?.video?.id }.distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(null) else profiles.reaction(id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _recommendations = MutableStateFlow<List<Video>>(emptyList())

    /** Рекомендации под плеером (второй Вниз): популярное в регионе, без текущего видео; грузятся при первом показе. */
    val recommendations: StateFlow<List<Video>> = _recommendations.asStateFlow()
    private var recommendationsLoaded = false

    /**
     * Пока о человеке ничего не известно (нет лайков и истории) — популярное в его регионе. Дальше опираемся на вкусы:
     * «похожие» к недавно просмотренному и лайкнутому, каждое четвёртое место — региональное, как на «Главной».
     */
    fun loadRecommendations() {
        if (recommendationsLoaded) return
        recommendationsLoaded = true
        viewModelScope.launch {
            val current = controller.state.value.videoId
            val liked = profiles.likedVideoIds().first()
            val recent = library.history.first().take(10).map { it.video.id }
            val disliked = profiles.dislikedVideoIds.first()
            val seeds = Recommendations.seeds(liked, recent, disliked)
            val regional = youtube.regionalPopular().getOrNull().orEmpty()
            val list = if (seeds.isEmpty()) {
                regional
            } else {
                val related = kotlinx.coroutines.coroutineScope {
                    seeds.map { id -> async { (youtube.videoDetails(id) as? AppResult.Success)?.value?.related.orEmpty() } }.awaitAll()
                }
                val exclude = library.progress.first().keys + disliked + seeds
                Recommendations.withRegional(Recommendations.mix(related, exclude), regional, exclude)
            }
            _recommendations.value = list.filter { it.id != current }
        }
    }

    /** Очередь воспроизведения (только в памяти) и её редактирование. */
    val queue: StateFlow<List<Video>> = library.queue.items
    fun queueAdd(video: Video) = library.queue.add(video)
    fun queueRemove(id: String) = library.queue.remove(id)
    fun queueMove(id: String, delta: Int) = library.queue.move(id, delta)
    fun queueClear() = library.queue.clear()

    // Со входом отметка и подписка берутся из аккаунта: на телефоне видео могли лайкнуть или подписаться
    init {
        viewModelScope.launch {
            controller.state.map { it.details?.video }.distinctUntilChangedBy { it?.id }.collect { video ->
                if (video == null) return@collect
                val state = accountActions.videoState(video.id) ?: return@collect
                if (reaction.value != state.reaction) profiles.setReaction(video.id, state.reaction)
                val channel = video.channelId
                if (state.subscribed == true && channel != null && !library.isSubscribed(channel).first()) {
                    library.subscribe(channel, video.channelName.orEmpty(), null)
                }
            }
        }
    }

    // Со входом просмотр пишется в историю аккаунта (редкие отчёты); сбой не влияет на воспроизведение
    init {
        viewModelScope.launch {
            controller.state
                .sample(5_000)
                .filter { it.isPlaying && !it.isLive && it.videoId != null && it.durationMs > 0 }
                .collect { s ->
                    runCatching { watchReporter.report(s.videoId!!, s.positionMs / 1000f, s.durationMs / 1000f) }
                }
        }
    }

    /** Повторное нажатие снимает отметку. */
    fun toggleReaction(value: Reaction) {
        val id = controller.state.value.details?.video?.id ?: return
        val before = reaction.value
        val next = if (before == value) null else value
        viewModelScope.launch { profiles.setReaction(id, next) }
        rememberTaste(before, next)
        // Со входом отметка уходит и в аккаунт YouTube; не зависит от экрана, поэтому в общем scope.
        // Если не удалось, локальная отметка остаётся: она нужна и без аккаунта.
        appScope.launch { accountActions.react(id, before, next) }
    }

    /** Лайк и дизлайк меняют вкус в музыке: чем больше нравится исполнитель, тем чаще он в рекомендациях «Музыки». */
    private fun rememberTaste(before: Reaction?, next: Reaction?) {
        val video = controller.state.value.details?.video ?: return
        val name = video.channelName ?: return
        val key = video.channelId ?: name
        val musical = name.endsWith(" - Topic") || name.endsWith("VEVO", ignoreCase = true)
        val clean = name.removeSuffix(" - Topic").removeSuffix("VEVO").trim()
        appScope.launch {
            before?.let { musicTaste.undoReact(key, wasLike = it == Reaction.LIKE) }
            next?.let { musicTaste.react(key, clean, like = it == Reaction.LIKE, looksMusical = musical) }
        }
    }

    private var commentsPager: Pager<Comment>? = null
    private val _comments = MutableStateFlow<PagedState<Comment>?>(null)
    val comments: StateFlow<PagedState<Comment>?> = _comments.asStateFlow()

    /** Комментарии грузятся только при открытии панели. */
    fun openComments() {
        val id = controller.state.value.videoId ?: return
        if (commentsPager != null) return
        val pager = Pager<Comment>(viewModelScope, { it.id }) { token -> youtube.comments(id, token) }
        commentsPager = pager
        viewModelScope.launch { pager.state.collect { _comments.value = it } }
        pager.refresh()
    }

    fun loadMoreComments() = commentsPager?.loadMore()

    val state: StateFlow<PlayerState> = controller.state

    /** Плейлист, из которого запущено видео: следующее видео берётся из него. */
    val playlistId: String?

    /** Открыто в режиме «только аудио»: следующие видео тоже открываются так. */
    val audioOnly: Boolean

    init {
        // Имена аргументов — поля маршрута Watch(videoId, playlistId, startMs) в app
        val videoId: String = checkNotNull(savedStateHandle["videoId"]) { "Нет videoId" }
        val startMs: Long = savedStateHandle["startMs"] ?: 0L
        playlistId = savedStateHandle["playlistId"]
        audioOnly = savedStateHandle["audioOnly"] ?: false
        controller.load(videoId, startMs, playlistId, audioOnly)
        // Рекомендации готовятся заранее, чтобы второй Вниз открывал их сразу
        loadRecommendations()
        // Сразу после ошибки разбора — тихая проверка обновления (SPEC 10.5, п. 1)
        viewModelScope.launch {
            controller.state.map { it.error }.distinctUntilChanged().collect { error ->
                if (error == AppError.ExtractionBroken) updates.check(force = true)
            }
        }
    }

    /** «Проверить обновление» на экране ошибки (SPEC 3, 10.5). */
    fun checkForUpdates() {
        viewModelScope.launch { updates.check(force = true, userInitiated = true) }
    }

    override fun onCleared() {
        controller.release()
    }
}
