package dev.randylahey.seizureguard.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.randylahey.seizureguard.data.Settings
import dev.randylahey.seizureguard.service.MonitorService
import dev.randylahey.seizureguard.service.MonitorState
import dev.randylahey.seizureguard.service.batteryOptimizationIntent
import dev.randylahey.seizureguard.service.isBatteryOptimizationIgnored
import dev.randylahey.seizureguard.ui.theme.SeizureGuardTheme
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { SeizureGuardTheme { Surface { HomeScreen() } } }
    }
}

@Composable
private fun HomeScreen() {
    val context = LocalContext.current
    val settings = remember { Settings(context) }

    val status by MonitorState.status.collectAsStateWithLifecycle()
    val magnitude by MonitorState.magnitude.collectAsStateWithLifecycle()
    val variance by MonitorState.variance.collectAsStateWithLifecycle()
    val frequency by MonitorState.frequency.collectAsStateWithLifecycle()
    val rate by MonitorState.sampleRate.collectAsStateWithLifecycle()
    val lastEvent by MonitorState.lastEvent.collectAsStateWithLifecycle()
    val pending by MonitorState.pendingCount.collectAsStateWithLifecycle()

    // Re-read permission state whenever we come back from a settings screen.
    var permissionTick by remember { mutableIntStateOf(0) }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissionTick++ }

    val needed = remember(permissionTick) {
        buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val batteryOk = remember(permissionTick) { context.isBatteryOptimizationIgnored() }
    val overlayOk = remember(permissionTick) { AndroidSettings.canDrawOverlays(context) }

    var token by remember { mutableStateOf(settings.botToken) }
    var chatId by remember { mutableStateOf(settings.chatId) }
    var countdown by remember { mutableIntStateOf(settings.countdownSeconds) }
    var detectSeizure by remember { mutableStateOf(settings.detectSeizure) }
    var detectFall by remember { mutableStateOf(settings.detectFall) }
    var keepAwake by remember { mutableStateOf(settings.keepCpuAwake) }
    var includeLocation by remember { mutableStateOf(settings.includeLocation) }

    val running = status != MonitorState.Status.STOPPED

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Text("SeizureGuard", fontSize = 30.sp, fontWeight = FontWeight.Black)

        // ---------- status ----------
        Card(
            colors = CardDefaults.cardColors(
                containerColor = when (status) {
                    MonitorState.Status.MONITORING -> MaterialTheme.colorScheme.primaryContainer
                    MonitorState.Status.FAILED -> MaterialTheme.colorScheme.errorContainer
                    else -> MaterialTheme.colorScheme.surfaceVariant
                }
            )
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    when (status) {
                        MonitorState.Status.STOPPED -> "Not monitoring"
                        MonitorState.Status.MONITORING -> "Monitoring"
                        MonitorState.Status.COUNTDOWN -> "COUNTDOWN"
                        MonitorState.Status.SENDING -> "Sending alert…"
                        MonitorState.Status.SENT -> "Alert sent"
                        MonitorState.Status.FAILED -> "ALERT FAILED TO SEND"
                    },
                    fontSize = 22.sp, fontWeight = FontWeight.Bold,
                )
                lastEvent?.let { Text(it, fontSize = 14.sp) }
                if (pending > 0) {
                    Text(
                        "$pending alert(s) queued and not delivered.",
                        color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold,
                    )
                    TextButton(onClick = { MonitorService.flush(context) }) { Text("Retry now") }
                }

                Button(
                    onClick = {
                        if (running) MonitorService.stop(context)
                        else {
                            permLauncher.launch(needed.toTypedArray())
                            MonitorService.start(context)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                ) {
                    Text(if (running) "STOP MONITORING" else "START MONITORING", fontSize = 18.sp)
                }
            }
        }

        // ---------- panic ----------
        Button(
            onClick = { MonitorService.panic(context) },
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFFB3261E), contentColor = Color.White
            ),
            modifier = Modifier.fillMaxWidth().height(72.dp),
        ) {
            Text("PANIC — ALERT MELISSA", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            "Starts the same ${countdown}s countdown, so a mis-tap can still be cancelled.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // ---------- setup checklist ----------
        SectionCard("Setup") {
            CheckRow(
                label = "Notifications & location",
                ok = permissionTick >= 0 && needed.all {
                    context.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED
                },
                action = "Grant",
            ) { permLauncher.launch(needed.toTypedArray()) }

            CheckRow(
                label = "Ignore battery optimisation",
                detail = "Without this Android will eventually kill monitoring.",
                ok = batteryOk,
                action = "Open",
            ) {
                context.startActivity(context.batteryOptimizationIntent())
                permissionTick++
            }

            CheckRow(
                label = "Display over other apps",
                detail = "Lets the countdown appear instantly from the background.",
                ok = overlayOk,
                action = "Open",
            ) {
                context.startActivity(
                    Intent(
                        AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                )
                permissionTick++
            }

            CheckRow(
                label = "Telegram configured",
                ok = settings.isConfigured,
                action = "Test",
            ) { MonitorService.test(context) }
        }

        // ---------- live readout ----------
        SectionCard("Live sensor") {
            Text(
                "Use this to calibrate on the real device. Shake the phone the way a " +
                    "seizure would and watch whether variance clears the threshold and " +
                    "frequency lands in the 3–8 Hz band.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Reading("magnitude", magnitude, "g")
            Reading("variance", variance, "g²  (threshold ${fmt(settings.seizureVariance)})")
            Reading("frequency", frequency, "Hz  (band 3.0–8.0)")
            Reading("sample rate", rate, "Hz  (target 50)")
        }

        // ---------- settings ----------
        SectionCard("Alerting") {
            OutlinedTextField(
                value = token,
                onValueChange = { token = it; settings.botToken = it },
                label = { Text("Telegram bot token") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = chatId,
                onValueChange = { chatId = it; settings.chatId = it },
                label = { Text("Recipient chat ID") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))

            Text("Countdown before alerting: ${countdown}s")
            Slider(
                value = countdown.toFloat(),
                onValueChange = { countdown = it.toInt(); settings.countdownSeconds = it.toInt() },
                valueRange = 10f..60f,
                steps = 9,
            )

            SwitchRow("Detect seizures", detectSeizure) { detectSeizure = it; settings.detectSeizure = it }
            SwitchRow("Detect falls", detectFall) { detectFall = it; settings.detectFall = it }
            SwitchRow("Include location in alerts", includeLocation) {
                includeLocation = it; settings.includeLocation = it
            }
            SwitchRow(
                "Keep CPU awake while monitoring", keepAwake,
                detail = "Required for reliable detection with the screen off. Costs battery.",
            ) { keepAwake = it; settings.keepCpuAwake = it }

            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { MonitorService.test(context) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Send test message") }

            if (running) {
                Text(
                    "Restart monitoring for detection changes to take effect.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }

        SectionCard("If Chris is having a seizure") {
            Text(
                "• Stay with him. Time it.\n" +
                    "• Ease him to the floor, turn him on his side.\n" +
                    "• Put something soft under his head. Loosen anything tight around the neck.\n" +
                    "• Do NOT hold him down. Do NOT put anything in his mouth.\n" +
                    "• Call 911 if: it lasts over 5 minutes, another follows immediately, " +
                    "he is injured, has trouble breathing, or does not wake up afterwards.\n" +
                    "• Stay until he is fully alert. He may be confused for a while.",
                fontSize = 14.sp, lineHeight = 20.sp,
            )
        }

        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card {
        Column(Modifier.padding(16.dp)) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun CheckRow(
    label: String,
    ok: Boolean,
    action: String,
    detail: String? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (ok) "✅" else "⚠️", fontSize = 18.sp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 15.sp)
            detail?.let {
                Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        TextButton(onClick = onClick) { Text(action) }
    }
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    detail: String? = null,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 15.sp)
            detail?.let {
                Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Reading(label: String, value: Float, unit: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, Modifier.width(110.dp), fontSize = 13.sp)
        Text(
            fmt(value), fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold, fontSize = 13.sp,
        )
        Spacer(Modifier.width(8.dp))
        Text(unit, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun fmt(v: Float) = String.format(Locale.US, "%.2f", v)
