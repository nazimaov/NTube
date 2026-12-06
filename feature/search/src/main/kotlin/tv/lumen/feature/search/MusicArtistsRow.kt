package tv.lumen.feature.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import tv.lumen.core.datastore.MyArtist
import tv.lumen.core.designsystem.theme.LumenColors
import tv.lumen.core.model.ChannelSummary

/** Ряд своих исполнителей: круглые аватары и в конце круг с плюсом, который открывает окно добавления. */
@Composable
internal fun MusicArtistsRow(viewModel: MusicViewModel, onOpenChannel: (String) -> Unit) {
    val artists by viewModel.artists.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
        modifier = Modifier.offset(x = (-14).dp).focusRestorer(),
    ) {
        items(artists, key = { it.channelId ?: it.name }) { a ->
            ArtistCircle(
                artist = a,
                onClick = { a.channelId?.let(onOpenChannel) ?: viewModel.searchArtistByName(a.name) },
                onLongClick = { viewModel.removeArtist(a) },
            )
        }
        item(key = "add") {
            CircleSurface(onClick = { adding = true }, onLongClick = null, label = stringResource(R.string.music_artist_add)) {
                Box(Modifier.size(120.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.music_artist_add), modifier = Modifier.size(48.dp))
                }
            }
        }
    }
    if (artists.isNotEmpty()) {
        Text(
            stringResource(R.string.music_artist_remove_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (adding) {
        AddArtistDialog(
            find = viewModel::findArtists,
            onAdd = { viewModel.addArtist(it); adding = false },
            onDismiss = { adding = false },
        )
    }
}

@Composable
private fun ArtistCircle(artist: MyArtist, onClick: () -> Unit, onLongClick: () -> Unit) {
    CircleSurface(onClick = onClick, onLongClick = onLongClick, label = artist.name) {
        if (artist.avatarUrl != null) {
            AsyncImage(
                model = artist.avatarUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(120.dp).background(MaterialTheme.colorScheme.surfaceVariant),
            )
        } else {
            Box(Modifier.size(120.dp).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                Text(artist.name.take(1).uppercase(), style = MaterialTheme.typography.displaySmall)
            }
        }
    }
}

/** Круглая кнопка 120 dp с подписью снизу; у фокуса видна рамка. */
@Composable
private fun CircleSurface(onClick: () -> Unit, onLongClick: (() -> Unit)?, label: String, content: @Composable () -> Unit) {
    Column(modifier = Modifier.width(132.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            onClick = onClick,
            onLongClick = onLongClick,
            shape = ClickableSurfaceDefaults.shape(CircleShape),
            colors = ClickableSurfaceDefaults.colors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
            border = ClickableSurfaceDefaults.border(
                border = Border(BorderStroke(2.dp, MaterialTheme.colorScheme.border.copy(alpha = 0.5f)), shape = CircleShape),
                focusedBorder = Border(BorderStroke(3.dp, LumenColors.FocusRing), shape = CircleShape),
            ),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
            modifier = Modifier.size(120.dp),
        ) { content() }
        Text(label, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Окно «Добавить артиста»: вводишь имя, ниже появляются найденные каналы; если нужного нет,
 * кнопка добавляет имя как есть.
 */
@Composable
private fun AddArtistDialog(find: suspend (String) -> List<ChannelSummary>, onAdd: (MyArtist) -> Unit, onDismiss: () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    val firstResult = remember { FocusRequester() }
    var name by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<ChannelSummary>>(emptyList()) }
    fun toResults() { keyboard?.hide(); if (found.isNotEmpty()) runCatching { firstResult.requestFocus() } }
    LaunchedEffect(name) {
        if (name.isBlank()) { found = emptyList(); return@LaunchedEffect }
        delay(400)
        found = runCatching { find(name.trim()) }.getOrDefault(emptyList())
    }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .width(640.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp))
                .padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.music_artist_add), style = MaterialTheme.typography.titleLarge)
            SearchField(
                hint = R.string.music_artist_hint,
                value = name,
                onValueChange = { name = it },
                onSearch = { toResults() },
                // Клавиатуру закрывает «Назад»; потом «Вниз» ведёт к найденным артистам
                modifier = Modifier.onPreviewKeyEvent { e ->
                    if (e.key == Key.DirectionDown) {
                        if (e.type == KeyEventType.KeyDown) {
                            toResults()
                        }
                        true
                    } else {
                        false
                    }
                },
            )
            found.forEachIndexed { i, c ->
                ListItem(
                    modifier = if (i == 0) Modifier.focusRequester(firstResult) else Modifier,
                    selected = false,
                    onClick = { onAdd(MyArtist(c.name, c.id, c.avatarUrl)) },
                    headlineContent = { Text(c.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = {
                        AsyncImage(
                            model = c.avatarUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface),
                        )
                    },
                )
            }
            if (name.isNotBlank()) {
                Button(onClick = { onAdd(MyArtist(name.trim())) }) {
                    Text(stringResource(R.string.music_artist_add_typed, name.trim()), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
