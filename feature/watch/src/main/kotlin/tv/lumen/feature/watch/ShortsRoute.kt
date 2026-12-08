package tv.lumen.feature.watch

import android.graphics.Color as AndroidColor
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.zIndex
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.ListItem
import androidx.tv.material3.Surface
import tv.lumen.core.designsystem.component.ChannelAvatar
import tv.lumen.core.designsystem.component.swallowOpeningKeyPress
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.ui.text.style.TextAlign
import tv.lumen.core.designsystem.component.LocalBackOverride
import tv.lumen.core.designsystem.component.LumenIcons
import tv.lumen.core.designsystem.component.PlayerIconButton
import tv.lumen.core.designsystem.format.formatCompact
import tv.lumen.core.model.Reaction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import tv.lumen.core.designsystem.component.LoadingState
import tv.lumen.core.designsystem.theme.LumenColors
import tv.lumen.player.PlayerController

/**
 * Раздел «Shorts»: вертикальный ролик по центру экрана, по бокам чёрные поля, как у YouTube на ТВ.
 * На ролике: Вниз — следующий, Вверх — предыдущий, ОК — пауза, Вправо — кнопки (лайк, дизлайк, подписка,
 * комментарии), Влево — в боковое меню. На кнопках Вверх/Вниз переходят между ними, Влево — обратно к ролику.
 */
@Composable
fun ShortsRoute(onOpenChannel: (String) -> Unit, modifier: Modifier = Modifier, viewModel: ShortsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val playerState by viewModel.player.collectAsStateWithLifecycle()
    val reaction by viewModel.reaction.collectAsStateWithLifecycle()
    val comments by viewModel.comments.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    val commentsButton = remember { FocusRequester() }
    val likeButton = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    var commentsOpen by remember { mutableStateOf(false) }
    var channelMenu by remember { mutableStateOf(false) }
    val backOverride = LocalBackOverride.current

    // Ролик звучит, только пока экран открыт и приложение на виду
    DisposableEffect(viewModel) {
        viewModel.resume()
        onDispose { viewModel.leave() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.leave() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.resume() }
    LaunchedEffect(state.items.isNotEmpty()) { runCatching { focus.requestFocus() } }
    // Обложки двух следующих роликов скачиваются заранее: при перелистывании сразу видна картинка, а не чёрный экран
    val context = LocalContext.current
    LaunchedEffect(state.index, state.items.size) {
        val loader = SingletonImageLoader.get(context)
        state.items.drop(state.index + 1).take(2).mapNotNull { it.thumbnailUrl }.forEach { url ->
            loader.enqueue(ImageRequest.Builder(context).data(url).build())
        }
    }

    fun closeComments() {
        commentsOpen = false
        viewModel.closeComments()
        runCatching { commentsButton.requestFocus() }
    }
    // Пока открыты комментарии, «Назад» закрывает их, а не уводит в меню
    DisposableEffect(commentsOpen, backOverride) {
        if (commentsOpen) backOverride?.handler = { closeComments() }
        onDispose { backOverride?.handler = null }
    }
    // Перелистнули ролик — комментарии были к прошлому
    LaunchedEffect(state.current?.id) { if (commentsOpen) closeComments() }

    Box(modifier = modifier.fillMaxSize().background(Color.Black)) {
        when {
            state.items.isNotEmpty() -> {
                ShortsSurface(viewModel.controller)
                // Пока у нового ролика нет первого кадра — его обложка: листание выглядит мгновенным, без чёрной вспышки
                val poster = state.current?.thumbnailUrl
                if (!playerState.firstFrame && poster != null) {
                    AsyncImage(
                        model = poster,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.align(Alignment.Center).fillMaxHeight().aspectRatio(9f / 16f),
                    )
                }
                if (playerState.busy) LoadingState(Modifier.align(Alignment.Center))
                // Затемнение снизу: подписи читаются и на светлом видео
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(160.dp)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f)))),
                )
                state.current?.let { video ->
                    Column(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 48.dp, bottom = 32.dp)
                            .widthIn(max = 320.dp),
                    ) {
                        Text(video.title, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        video.channelName?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = LumenColors.TextSecondary, maxLines = 1) }
                        if (playerState.paused) {
                            Text("❚❚", style = MaterialTheme.typography.titleMedium, color = Color.White)
                        }
                    }
                }
                // На последнем ролике, пока догружаются следующие, — видно, что лента не застряла
                if (state.loadingMore && state.index == state.items.lastIndex) {
                    Text(
                        stringResource(R.string.shorts_loading_more),
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 32.dp)
                            .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(8.dp)).padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                // Подсказки друг под другом; яркие, пока пульт управляет роликом, тусклые — когда выбраны кнопки
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = 32.dp),
                ) {
                    val hintColor = if (focused) Color.White else LumenColors.TextSecondary
                    listOf(R.string.shorts_hint_scroll, R.string.shorts_hint_pause).forEach {
                        Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = hintColor)
                    }
                }

                Row(Modifier.fillMaxSize()) {
                    // Область ролика: принимает пульт; что она в фокусе, видно по ярким подсказкам справа снизу
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .focusRequester(focus)
                            .onFocusChanged { focused = it.isFocused }
                            .focusable()
                            .onKeyEvent { e ->
                                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                                when (e.key) {
                                    Key.DirectionDown, Key.MediaNext, Key.ChannelDown -> { viewModel.next(); true }
                                    Key.DirectionUp, Key.MediaPrevious, Key.ChannelUp -> { viewModel.previous(); true }
                                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.MediaPlayPause, Key.Spacebar -> { viewModel.togglePlayPause(); true }
                                    Key.MediaPlay -> { viewModel.resume(); true }
                                    Key.MediaPause -> { viewModel.pause(); true }
                                    else -> false
                                }
                            },
                    )
                    // Кнопки справа от ролика, как у Shorts на ТВ
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
                        // Вправо с ролика — сначала на «Нравится», потом — на кнопку, где был фокус
                        modifier = Modifier.width(150.dp).fillMaxHeight().padding(end = 24.dp).focusRestorer(likeButton).focusGroup(),
                    ) {
                        val likes = playerState.likeCount
                        PlayerIconButton(
                            icon = Icons.Filled.ThumbUp,
                            label = stringResource(R.string.watch_like),
                            caption = likes?.let { formatCompact(it + if (reaction == Reaction.LIKE) 1 else 0) },
                            active = reaction == Reaction.LIKE,
                            onClick = { viewModel.toggleReaction(Reaction.LIKE) },
                            modifier = Modifier.focusRequester(likeButton),
                        )
                        PlayerIconButton(
                            icon = LumenIcons.ThumbDown,
                            label = stringResource(R.string.watch_dislike),
                            active = reaction == Reaction.DISLIKE,
                            onClick = { viewModel.toggleReaction(Reaction.DISLIKE) },
                        )
                        state.current?.let { video ->
                            ChannelButton(
                                avatarUrl = playerState.channelAvatarUrl ?: video.channelAvatarUrl,
                                name = video.channelName,
                                subscribed = playerState.isSubscribed,
                                onClick = { channelMenu = true },
                            )
                        }
                        PlayerIconButton(
                            icon = LumenIcons.Comment,
                            label = stringResource(R.string.watch_comments),
                            onClick = { commentsOpen = true; viewModel.openComments() },
                            modifier = Modifier.focusRequester(commentsButton),
                        )
                    }
                }
                val channelVideo = state.current
                if (channelMenu && channelVideo != null) {
                    ChannelActionsDialog(
                        name = channelVideo.channelName.orEmpty(),
                        subscribed = playerState.isSubscribed,
                        onOpen = channelVideo.channelId?.let { id -> { onOpenChannel(id) } },
                        onToggleSubscribe = viewModel::toggleSubscribe,
                        onDismiss = { channelMenu = false },
                    )
                }
                if (commentsOpen) {
                    CommentsPanel(comments, viewModel::loadMoreComments, Modifier.align(Alignment.CenterEnd))
                }
            }
            state.loading -> LoadingState(Modifier.align(Alignment.Center))
            else -> Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.align(Alignment.Center),
            ) {
                val retry = remember { FocusRequester() }
                Text(stringResource(R.string.shorts_empty), color = Color.White)
                Button(onClick = viewModel::retry, modifier = Modifier.focusRequester(retry)) { Text(stringResource(R.string.shorts_retry)) }
                LaunchedEffect(Unit) { runCatching { retry.requestFocus() } }
            }
        }
    }
}

/**
 * Аватар канала ролика вместо отдельной кнопки подписки; пока не подписаны — красный плюс в углу.
 * ОК открывает окно «Перейти на канал / Подписаться».
 */
@Composable
private fun ChannelButton(avatarUrl: String?, name: String?, subscribed: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box {
            Surface(
                onClick = onClick,
                shape = ClickableSurfaceDefaults.shape(CircleShape),
                colors = ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.Transparent),
                border = ClickableSurfaceDefaults.border(
                    focusedBorder = Border(BorderStroke(3.dp, LumenColors.FocusRing), shape = CircleShape),
                ),
                scale = ClickableSurfaceDefaults.scale(focusedScale = 1.1f),
                modifier = Modifier.size(52.dp).onFocusChanged { focused = it.hasFocus },
            ) {
                ChannelAvatar(avatarUrl, name, size = 52.dp)
            }
            if (!subscribed) {
                Box(
                    contentAlignment = Alignment.Center,
                    // Аватар в фокусе поднимается над соседями и увеличивается — плюс должен остаться поверх него
                    modifier = Modifier.align(Alignment.BottomEnd).zIndex(2f)
                        .offset(x = if (focused) 7.dp else 4.dp, y = if (focused) 7.dp else 4.dp).size(22.dp)
                        .background(LumenColors.Red, CircleShape),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                }
            }
        }
        Text(
            stringResource(R.string.shorts_channel),
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            maxLines = 1,
            modifier = Modifier.alpha(if (focused) 1f else 0f),
        )
    }
}

/** Окно канала: перейти на страницу канала или подписаться (отписаться). */
@Composable
private fun ChannelActionsDialog(
    name: String,
    subscribed: Boolean,
    onOpen: (() -> Unit)?,
    onToggleSubscribe: () -> Unit,
    onDismiss: () -> Unit,
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .swallowOpeningKeyPress()
                .width(420.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val items = buildList<Pair<String, () -> Unit>> {
                onOpen?.let { add(stringResource(R.string.shorts_open_channel) to it) }
                add(stringResource(if (subscribed) R.string.shorts_unsubscribe else R.string.watch_subscribe) to onToggleSubscribe)
            }
            items.forEachIndexed { index, (label, action) ->
                ListItem(
                    selected = false,
                    onClick = { onDismiss(); action() },
                    headlineContent = { Text(label) },
                    modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
                )
            }
        }
    }
}

/** Видео вписывается в высоту экрана: вертикальный ролик по центру, по бокам чёрное. */
@OptIn(UnstableApi::class)
@Composable
private fun ShortsSurface(controller: PlayerController) {
    AndroidView(
        factory = { context ->
            PlayerView(context).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                useController = false
                isFocusable = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                setShutterBackgroundColor(AndroidColor.BLACK)
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                keepScreenOn = true
                player = controller.player
            }
        },
        onRelease = { view -> view.player = null },
        modifier = Modifier.fillMaxSize(),
    )
}
