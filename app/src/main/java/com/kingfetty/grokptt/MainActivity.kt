package com.kingfetty.grokptt

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private var a11yEnabled by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { MainScreen(a11yEnabled) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        a11yEnabled = isAccessibilityServiceEnabled(this)
        PowerKeyMonitor.refresh()
    }
}

fun isAccessibilityServiceEnabled(context: Context): Boolean {
    val am = context.getSystemService(AccessibilityManager::class.java) ?: return false
    return am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any {
        it.resolveInfo.serviceInfo.packageName == context.packageName &&
            it.resolveInfo.serviceInfo.name == PttAccessibilityService::class.java.name
    }
}

@Composable
private fun MainScreen(a11yEnabled: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val s by PttPrefs.flow.collectAsStateWithLifecycle()
    val status by PttState.status.collectAsStateWithLifecycle()
    val fgsRunning by PttForegroundService.running.collectAsStateWithLifecycle()
    val shizuku by PowerKeyMonitor.info.collectAsStateWithLifecycle()
    val log by PttLog.lines.collectAsStateWithLifecycle()

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        PttForegroundService.start(context)
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("GrokBot PTT Mute", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Hold a button to talk in Grok Bot voice chat; release to mute.", style = MaterialTheme.typography.bodyMedium)

        // ---------------- Status
        Section("Status") {
            val live = a11yEnabled && status.serviceConnected
            StatusLine("Accessibility service", if (live) "Enabled" else if (a11yEnabled) "Enabled (connecting...)" else "OFF", live)
            StatusLine("Grok Bot voice chat", if (status.voiceDetected) "Detected" else "Not detected", status.voiceDetected)
            StatusLine("Mic state (inferred)", if (status.talking) "Talking - ${status.muteState.label}" else status.muteState.label,
                status.muteState == MuteState.UNMUTED)
            if (s.trigger == TriggerMode.POWER_SHIZUKU) {
                StatusLine("Shizuku", shizuku.status.label + (shizuku.uid?.let { " (uid $it)" } ?: ""),
                    shizuku.status == PowerKeyMonitor.Status.MONITORING)
            }
            StatusLine("Status notification", if (fgsRunning) "Running" else "Stopped", fgsRunning)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Accessibility settings") }
                OutlinedButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                }) { Text("App info") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (fgsRunning) {
                    OutlinedButton(onClick = { PttForegroundService.stop(context) }) { Text("Stop notification") }
                } else {
                    Button(onClick = {
                        if (Build.VERSION.SDK_INT >= 33 &&
                            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else PttForegroundService.start(context)
                    }) { Text("Start status notification") }
                }
                OutlinedButton(onClick = {
                    context.packageManager.getLaunchIntentForPackage(GrokUi.GROK_PACKAGE)?.let { context.startActivity(it) }
                        ?: PttLog.w("Grok Bot (${GrokUi.GROK_PACKAGE}) is not installed")
                }) { Text("Open Grok Bot") }
            }
        }

        // ---------------- Trigger
        Section("Trigger") {
            ToggleRow("Push-to-talk enabled", s.enabled) { v -> PttPrefs.update { it.copy(enabled = v) } }
            TriggerMode.entries.forEach { m ->
                RadioRow(m.label, s.trigger == m) { PttPrefs.update { it.copy(trigger = m) } }
            }
            if (s.trigger == TriggerMode.POWER_SHIZUKU) {
                Text("Power button needs Shizuku (see README). Long-press power still opens your default assistant.",
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { PowerKeyMonitor.requestPermission() }) { Text("Grant Shizuku") }
                    OutlinedButton(onClick = {
                        context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")?.let { context.startActivity(it) }
                            ?: PttLog.w("Shizuku app not installed")
                    }) { Text("Open Shizuku") }
                }
                NumberSetting("Press delay before unmute (ms, 0 = immediate)", s.powerPressDelayMs) { v -> PttPrefs.update { it.copy(powerPressDelayMs = v) } }
                NumberSetting("Auto-mute after max hold (ms, 0 = never)", s.powerMaxHoldMs) { v -> PttPrefs.update { it.copy(powerMaxHoldMs = v) } }
                ToggleRow("Ignore power presses that wake the screen", s.powerIgnoreWhenScreenOff) { v -> PttPrefs.update { it.copy(powerIgnoreWhenScreenOff = v) } }
                ToggleRow("Also use volume key as fallback", s.volumeFallback) { v -> PttPrefs.update { it.copy(volumeFallback = v) } }
            }
            if (s.volumeActive()) {
                Text("Volume key", style = MaterialTheme.typography.labelLarge)
                ToggleRow("Lock volume while PTT is held", s.lockVolume) { v -> PttPrefs.update { it.copy(lockVolume = v) } }
                KeyChoice.entries.forEach { k ->
                    RadioRow(k.label, s.keyChoice == k) { PttPrefs.update { it.copy(keyChoice = k) } }
                }
            }
            NumberSetting("Release delay (ms)", s.releaseDelayMs) { v -> PttPrefs.update { it.copy(releaseDelayMs = v) } }
            NumberSetting("Debounce between clicks (ms)", s.debounceMs) { v -> PttPrefs.update { it.copy(debounceMs = v) } }
            ToggleRow("Haptic tick on press/release", s.haptics) { v -> PttPrefs.update { it.copy(haptics = v) } }
        }

        // ---------------- Overlay
        Section("Floating PTT button") {
            ToggleRow("Show overlay button", s.overlayEnabled) { v -> PttPrefs.update { it.copy(overlayEnabled = v) } }
            ToggleRow("Only while Grok Bot is in front", s.overlayOnlyInGrok) { v -> PttPrefs.update { it.copy(overlayOnlyInGrok = v) } }
            Text("Hold the round button to talk; drag the small grip above it to move it.", style = MaterialTheme.typography.bodySmall)
        }

        // ---------------- Labels
        Section("Grok UI matching") {
            TextSetting("Unmute label (shown while muted)", s.unmuteLabel) { v -> PttPrefs.update { it.copy(unmuteLabel = v) } }
            TextSetting("Mute label (shown while unmuted)", s.muteLabel) { v -> PttPrefs.update { it.copy(muteLabel = v) } }
            TextSetting("Unmute view id (optional)", s.unmuteViewId) { v -> PttPrefs.update { it.copy(unmuteViewId = v) } }
            TextSetting("Mute view id (optional)", s.muteViewId) { v -> PttPrefs.update { it.copy(muteViewId = v) } }
            TextSetting("Voice-screen markers (comma separated)", s.voiceMarkers) { v -> PttPrefs.update { it.copy(voiceMarkers = v) } }
            TextSetting("Voice island view ids (comma separated)", s.islandIds) { v -> PttPrefs.update { it.copy(islandIds = v) } }
            ToggleRow("Tap voice island if Mute/Unmute not visible", s.islandFallback) { v -> PttPrefs.update { it.copy(islandFallback = v) } }
            TextButton(onClick = { PttPrefs.update { PttSettings(enabled = it.enabled, trigger = it.trigger, overlayX = it.overlayX, overlayY = it.overlayY) } }) {
                Text("Reset all settings to defaults")
            }
        }

        // ---------------- Dump
        Section("Dump Grok UI (for tuning labels)") {
            Text("Starts a 5 s countdown: switch to the Grok voice chat before it ends. The view tree is written to " +
                "Android/data/${context.packageName}/files/dumps/ and logcat (tag GrokPTT). You can also use the " +
                "notification's \"Dump Grok UI\" action, or: adb shell am broadcast -a ${PttAccessibilityService.ACTION_DUMP_UI}",
                style = MaterialTheme.typography.bodySmall)
            var countdown by remember { mutableIntStateOf(0) }
            LaunchedEffect(countdown) { if (countdown > 0) { delay(1000); countdown-- } }
            Button(enabled = countdown == 0, onClick = {
                val svc = PttAccessibilityService.instance
                if (svc == null) PttLog.w("Enable the accessibility service first") else { svc.scheduleDump(5000); countdown = 5 }
            }) { Text(if (countdown > 0) "Dumping in $countdown..." else "Dump Grok UI in 5 s") }
            status.lastDumpPath?.let { Text("Last dump: $it", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
        }

        // ---------------- Log
        Section("Recent log") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${log.size} lines (also logcat tag ${PttLog.TAG})", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { PttLog.clear() }) { Text("Clear") }
            }
            Text(
                if (log.isEmpty()) "(empty)" else log.takeLast(40).asReversed().joinToString("\n"),
                fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp,
            )
        }

        // ---------------- Help
        Section("How to use") {
            Text(
                """
                1. Tap "Accessibility settings", open GrokBot PTT Mute and turn it on.
                   Android 13+: if the switch is greyed out ("Restricted setting"), go to App info > ⋮ menu > "Allow restricted settings", then try again.
                2. Optional: start the status notification (keeps the app alive and shows live state).
                3. Open Grok Bot and start a voice chat, then mute yourself once.
                4. Hold the chosen trigger to talk; release to mute again. Outside Grok's voice screen keys behave normally.
                5. If nothing happens, check "Recent log" and run "Dump Grok UI" to see Grok's actual labels.
                Volume keys only work with the screen on and unlocked. Grok updates may rename the controls.
                """.trimIndent(),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.padding(8.dp))
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            HorizontalDivider()
            content()
        }
    }
}

@Composable
private fun StatusLine(label: String, value: String, good: Boolean) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
            color = if (good) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun RadioRow(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Text(label)
    }
}

@Composable
private fun TextSetting(label: String, value: String, onChange: (String) -> Unit) {
    var text by remember(value) { mutableStateOf(value) }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it; onChange(it) },
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun NumberSetting(label: String, value: Long, onChange: (Long) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    OutlinedTextField(
        value = text,
        onValueChange = { t ->
            text = t.filter { it.isDigit() }.take(6)
            text.toLongOrNull()?.let(onChange)
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}
