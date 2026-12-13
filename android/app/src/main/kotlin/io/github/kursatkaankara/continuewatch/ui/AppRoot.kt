package io.github.kursatkaankara.continuewatch.ui

import android.content.res.Configuration
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.kursatkaankara.continuewatch.core.Coordinator
import io.github.kursatkaankara.continuewatch.core.PlaybackRates
import io.github.kursatkaankara.continuewatch.core.SessionKind
import io.github.kursatkaankara.continuewatch.core.SessionStatus
import io.github.kursatkaankara.continuewatch.core.UiState
import io.github.kursatkaankara.continuewatch.core.estimatePosition
import io.github.kursatkaankara.continuewatch.core.formatTime
import io.github.kursatkaankara.continuewatch.core.isStale
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(
    coordinator: Coordinator,
    webView: WebView,
    versionName: String,
    onScanQr: ((Boolean) -> Unit) -> Unit,
    onOpenExternally: (String) -> Unit,
    onKeepScreenOn: (Boolean) -> Unit,
    onImmersive: (Boolean) -> Unit,
    onPinWidget: () -> Boolean,
) {
    val state by coordinator.state.collectAsStateWithLifecycle()
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showForceEnd by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val shownNotice = remember { mutableLongStateOf(0L) }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(1_000)
            value = System.currentTimeMillis()
        }
    }

    LaunchedEffect(state.notice?.id) {
        val n = state.notice ?: return@LaunchedEffect
        if (n.id != shownNotice.longValue) {
            shownNotice.longValue = n.id
            snackbar.showSnackbar(n.text)
        }
    }
    LaunchedEffect(state.localPlaying) { onKeepScreenOn(state.localPlaying) }

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val fullscreen = landscape && state.session != null && !showSettings
    LaunchedEffect(fullscreen) { onImmersive(fullscreen) }

    if (fullscreen) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            PlayerSurface(webView, Modifier.fillMaxSize())
        }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Continue Watch", fontWeight = FontWeight.SemiBold) },
                actions = {
                    ConnectionBadge(state)
                    IconButton(onClick = { showSettings = true }) { Icon(Icons.Filled.Settings, "Ayarlar") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)) {
                PlayerSurface(webView, Modifier.fillMaxSize())
                if (state.session == null) IdleOverlay()
            }
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.session != null) {
                    sessionContent(state, now, coordinator, onOpenExternally) { showForceEnd = true }
                } else {
                    startContent(state, coordinator) { showSettings = true }
                }
            }
        }
    }

    state.pendingStart?.let { p ->
        AlertDialog(
            onDismissRequest = { coordinator.cancelPendingStart() },
            icon = { Icon(Icons.Filled.Lock, null) },
            title = { Text("Odak oturumu başlatılsın mı?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(p.title.ifEmpty { "YouTube videosu" }, fontWeight = FontWeight.SemiBold)
                    Text(if (p.kind == SessionKind.PLAYLIST) "${p.items.size} videoluk oynatma listesi" else "Tek video")
                    Text(
                        "Oturum bitene kadar bu cihazda ve eşleşmiş cihazlarda başka video açılamaz.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = { Button(onClick = { coordinator.confirmStart() }) { Text("Başlat") } },
            dismissButton = { TextButton(onClick = { coordinator.cancelPendingStart() }) { Text("Vazgeç") } },
        )
    }

    if (showForceEnd) {
        ForceEndDialog(onDismiss = { showForceEnd = false }) { text ->
            if (coordinator.forceEnd(text)) showForceEnd = false
        }
    }

    if (showSettings) {
        BackHandler { showSettings = false }
        SettingsDialog(state, coordinator, versionName, onScanQr, onPinWidget) { showSettings = false }
    }
}

@Composable
fun PlayerSurface(webView: WebView, modifier: Modifier) {
    AndroidView(
        modifier = modifier,
        factory = {
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView
        },
    )
}

@Composable
private fun IdleOverlay() {
    Column(
        Modifier.fillMaxSize().background(Color(0xFF111114)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Filled.SmartDisplay, null, tint = Color(0xFFFF6B66), modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(8.dp))
        Text("Aktif oturum yok", color = Color.White, fontWeight = FontWeight.SemiBold)
        Text("Bir YouTube linki yapıştır ya da paylaş", color = Color(0xFFB0B0B8), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ConnectionBadge(state: UiState) {
    val (color, text) = when {
        !state.paired -> Color.Gray to "Eşleşmedi"
        state.linksUp == 0 -> Connecting to "Bağlanıyor"
        else -> {
            val online = state.peers.filter { it.online }
            Online to if (online.isEmpty()) "Bağlı" else online.joinToString { it.name }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 4.dp)) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(end = 4.dp).widthIn(max = 120.dp))
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.sessionContent(
    state: UiState,
    now: Long,
    coordinator: Coordinator,
    onOpenExternally: (String) -> Unit,
    onForceEnd: () -> Unit,
) {
    val s = state.session ?: return
    val pb = state.playback
    val index = state.currentIndex
    val currentId = state.currentVideoId

    item {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primaryContainer).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Lock, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                if (s.kind == SessionKind.PLAYLIST) "Odak modu: liste bitene kadar başka video açılamaz"
                else "Odak modu: video bitene kadar başka video açılamaz",
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    item {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val title = s.title.ifEmpty { currentId?.let { state.titleOf(it) } ?: "" }
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (s.kind == SessionKind.PLAYLIST) {
                Text("Video ${index + 1} / ${s.items.size} · ${s.watched.size} izlendi", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                if (currentId != null) Text(state.titleOf(currentId), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (pb != null && kotlin.math.abs(pb.rate - 1.0) > 0.01) {
                Text("Hız: ${PlaybackRates.label(pb.rate)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
            }
        }
    }

    if (state.remoteOwns && pb != null) {
        item {
            val stale = isStale(pb, now)
            val pos = formatTime(estimatePosition(pb, now))
            val dur = if (pb.duration > 0) " / " + formatTime(pb.duration) else ""
            val who = pb.deviceName.ifEmpty { "Diğer cihaz" }
            val line = when {
                pb.playing && !stale -> "$who üzerinde oynatılıyor · $pos$dur"
                pb.playing -> "$who · son konum $pos$dur"
                else -> "$who üzerinde duraklatıldı · $pos$dur"
            }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Devices, null)
                    Spacer(Modifier.width(10.dp))
                    Text(line, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { coordinator.continueHere() }) { Text("Burada devam et") }
                }
            }
        }
    }

    state.playerError?.let { err ->
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(err.message, color = MaterialTheme.colorScheme.onErrorContainer)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { coordinator.retryCurrent() }) { Text("Tekrar dene") }
                        OutlinedButton(onClick = { onOpenExternally(err.videoId) }) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("YouTube")
                        }
                        Button(onClick = { coordinator.skipCurrent() }) { Text("Atla") }
                    }
                }
            }
        }
    }

    item {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { coordinator.previous() }, enabled = index > 0) { Icon(Icons.Filled.SkipPrevious, "Önceki") }
            Spacer(Modifier.width(12.dp))
            Button(onClick = { coordinator.togglePlay() }, modifier = Modifier.height(48.dp)) {
                Icon(if (state.localPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, null)
                Spacer(Modifier.width(6.dp))
                Text(
                    when {
                        state.localPlaying -> "Duraklat"
                        state.remoteOwns -> "Burada devam et"
                        else -> "Oynat"
                    }
                )
            }
            Spacer(Modifier.width(12.dp))
            IconButton(onClick = { coordinator.next() }, enabled = index < s.items.size - 1) { Icon(Icons.Filled.SkipNext, "Sonraki") }
        }
    }

    if (s.kind == SessionKind.PLAYLIST) {
        item { HorizontalDivider() }
        itemsIndexed(s.items) { i, id ->
            val current = i == index
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .background(if (current) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when {
                    i in s.watched -> Icon(Icons.Filled.CheckCircle, "İzlendi", tint = Online, modifier = Modifier.size(18.dp))
                    current -> Icon(Icons.Filled.PlayArrow, "Şu an", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    else -> Icon(Icons.Outlined.Circle, null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(10.dp))
                Text("${i + 1}.", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                Spacer(Modifier.width(6.dp))
                Text(state.titleOf(id), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }

    item {
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onForceEnd) {
            Text("Oturumu zorla bitir…", color = MaterialTheme.colorScheme.error)
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.startContent(
    state: UiState,
    coordinator: Coordinator,
    onOpenSettings: () -> Unit,
) {
    if (!state.paired) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Mac ile eşleştir", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text(
                        "Bilgisayarda izlediğin yerden devam etmek için Mac uygulamasındaki QR kodu okut.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Button(onClick = onOpenSettings) { Text("Eşleştir") }
                }
            }
        }
    }
    item { LinkInput(state, coordinator) }
    item {
        Text(
            "İpucu: YouTube uygulamasında Paylaş → \"Continue Watch ile izle\" seçeneğini kullanabilirsin.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.secondary,
        )
    }
    if (state.history.isNotEmpty()) {
        item { Text("Geçmiş", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold) }
        val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.forLanguageTag("tr-TR"))
        itemsIndexed(state.history) { _, h ->
            Column(Modifier.fillMaxWidth()) {
                Text(h.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                val status = if (h.status == SessionStatus.COMPLETED) "tamamlandı" else "sonlandırıldı"
                val count = if (h.kind == SessionKind.PLAYLIST) "${h.watchedCount}/${h.count} video" else "video"
                Text("$count · $status · ${fmt.format(Date(h.finishedAt))}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
            }
        }
    }
}

@Composable
private fun LinkInput(state: UiState, coordinator: Coordinator) {
    var text by rememberSaveable { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("YouTube video ya da oynatma listesi linki") },
            singleLine = true,
            trailingIcon = {
                IconButton(onClick = { clipboard.getText()?.text?.let { text = it } }) {
                    Icon(Icons.Filled.ContentPaste, "Yapıştır")
                }
            },
        )
        Button(
            onClick = { coordinator.submitLink(text) },
            enabled = text.isNotBlank() && state.busy == null,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Odak oturumu başlat") }
        state.busy?.let {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { coordinator.cancelPendingStart() }) { Text("İptal") }
            }
        }
    }
}

@Composable
private fun ForceEndDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Oturumu zorla bitir") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Odak oturumları bitene kadar sürer. Yine de bitirmek istiyorsan aşağıya \"bitir\" yaz.")
                OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true, placeholder = { Text("bitir") })
            }
        },
        confirmButton = {
            FilledTonalButton(onClick = { onConfirm(text) }, enabled = Coordinator.isEndConfirmation(text)) { Text("Bitir") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Vazgeç") } },
    )
}
