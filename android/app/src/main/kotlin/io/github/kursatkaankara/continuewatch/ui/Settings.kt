package io.github.kursatkaankara.continuewatch.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.kursatkaankara.continuewatch.core.Coordinator
import io.github.kursatkaankara.continuewatch.core.PairingCode
import io.github.kursatkaankara.continuewatch.core.PlaybackRates
import io.github.kursatkaankara.continuewatch.core.UiState

@Composable
fun SettingsDialog(
    state: UiState,
    coordinator: Coordinator,
    versionName: String,
    onScanQr: ((Boolean) -> Unit) -> Unit,
    onPinWidget: () -> Boolean,
    onClose: () -> Unit,
) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Kapat") }
                    Text("Ayarlar", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                }
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    PairingSection(state, coordinator, onScanQr)
                    HorizontalDivider()
                    DeviceSection(state, coordinator)
                    HorizontalDivider()
                    PlaybackSection(state, coordinator)
                    HorizontalDivider()
                    WidgetSection(onPinWidget)
                    HorizontalDivider()
                    BrokerSection(state, coordinator)
                    HorizontalDivider()
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Hakkında", fontWeight = FontWeight.SemiBold)
                        Text("Continue Watch $versionName", style = MaterialTheme.typography.bodySmall)
                        Text(
                            "Mac ve telefon arasında YouTube izleme senkronizasyonu. Veriler uçtan uca şifrelenir (AES-256-GCM); " +
                                "sunucular yalnızca şifreli paketleri taşır.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun PairingSection(state: UiState, coordinator: Coordinator, onScanQr: ((Boolean) -> Unit) -> Unit) {
    var codeInput by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmUnpair by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Eşleştirme", fontWeight = FontWeight.SemiBold)
        val code = state.pairingCode
        if (code != null) {
            Card {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Eşleştirme kodu", style = MaterialTheme.typography.labelMedium)
                    SelectionContainer {
                        Text(PairingCode.format(code), fontFamily = FontFamily.Monospace, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Text(
                        "Diğer cihazda bu kodu gir. Aynı kodu kullanan tüm cihazlar senkronize olur.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                    Text("Sunucu bağlantısı: ${state.linksUp}/${state.linksTotal}", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (state.peers.isEmpty()) {
                Text("Henüz başka cihaz görünmedi.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
            }
            for (p in state.peers) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(if (p.online) Online else Color.Gray))
                    Spacer(Modifier.width(8.dp))
                    Text("${p.name} (${if (p.platform == "mac") "Mac" else "Android"}) · ${if (p.online) "çevrimiçi" else "çevrimdışı"}")
                }
            }
            OutlinedButton(onClick = { confirmUnpair = true }) { Text("Eşleşmeyi kaldır") }
        } else {
            Text(
                "Mac uygulamasında Ayarlar → Eşleştirme bölümündeki QR kodu okut ya da kodu elle gir.",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = { onScanQr { ok -> error = if (ok) null else "QR kod okunamadı ya da geçersiz." } }) {
                Icon(Icons.Filled.QrCodeScanner, null)
                Spacer(Modifier.width(8.dp))
                Text("QR kodu tara")
            }
            OutlinedTextField(
                value = codeInput,
                onValueChange = { codeInput = it; error = null },
                label = { Text("Eşleştirme kodu (XXXXX-XXXXX-XXXXX-XXXXX)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                isError = error != null,
                supportingText = { error?.let { Text(it) } },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (!coordinator.joinPairing(codeInput)) error = "Kod geçersiz: 20 karakter olmalı (0, 1, I, O yok)."
                }) { Text("Eşleştir") }
                TextButton(onClick = { coordinator.createPairing() }) { Text("Bu cihazda yeni kod oluştur") }
            }
        }
    }

    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text("Eşleşme kaldırılsın mı?") },
            text = { Text("Bu cihaz artık diğer cihazlarla senkronize olmaz. Tekrar eşleştirmek için kodu yeniden girmen gerekir.") },
            confirmButton = { Button(onClick = { coordinator.unpair(); confirmUnpair = false }) { Text("Kaldır") } },
            dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text("Vazgeç") } },
        )
    }
}

@Composable
private fun DeviceSection(state: UiState, coordinator: Coordinator) {
    var name by remember(state.deviceName) { mutableStateOf(state.deviceName) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Bu cihaz", fontWeight = FontWeight.SemiBold)
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Cihaz adı") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Button(onClick = { coordinator.setDeviceName(name) }, enabled = name.isNotBlank() && name != state.deviceName) { Text("Kaydet") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaybackSection(state: UiState, coordinator: Coordinator) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Varsayılan oynatma hızı", fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (r in PlaybackRates.ALL) {
                FilterChip(
                    selected = state.defaultRate == r,
                    onClick = { coordinator.setDefaultRate(r) },
                    label = { Text(if (r == 1.0) "Normal" else PlaybackRates.label(r)) },
                )
            }
        }
        Text(
            "Video bu telefonda her başladığında (yeni video, kaldığın yerden devam, sonraki video) bu hızla oynar. " +
                "İzlerken YouTube oynatıcısının menüsünden hızı değiştirirsen o hız oturum bitene kadar " +
                "iki cihazda da korunur.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.secondary,
        )
    }
}

@Composable
private fun WidgetSection(onPinWidget: () -> Boolean) {
    var unsupported by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Ana ekran widget'ı", fontWeight = FontWeight.SemiBold)
        Text(
            "Kaldığın sahneyi ana ekranda gösterir; dokununca video bu telefonda kaldığı yerden devam eder.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.secondary,
        )
        OutlinedButton(onClick = { unsupported = !onPinWidget() }) { Text("Ana ekrana ekle") }
        if (unsupported) {
            Text(
                "Başlatıcın bunu desteklemiyor. Ana ekranda boş bir yere uzun bas → Widget'lar → Continue Watch.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun BrokerSection(state: UiState, coordinator: Coordinator) {
    var text by remember(state.brokers) { mutableStateOf(state.brokers.joinToString("\n")) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Senkronizasyon sunucuları", fontWeight = FontWeight.SemiBold)
        Text(
            "MQTT-over-WebSocket adresleri (satır başına bir tane). Tüm cihazlarda aynı olmalı. Varsayılan herkese açık sunucular şifreli veriyi taşır.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.secondary,
        )
        OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(), minLines = 2)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { coordinator.setBrokers(text.lines()) }) { Text("Kaydet") }
            TextButton(onClick = { coordinator.setBrokers(emptyList()) }) { Text("Varsayılanlar") }
        }
    }
}
