package dev.randylahey.seizureguard.alert

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.randylahey.seizureguard.service.MonitorService
import dev.randylahey.seizureguard.ui.theme.SeizureGuardTheme
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The 30-second "are you OK?" screen.
 *
 * It only *displays* the countdown — the service owns the timer, so killing this
 * activity does not cancel the alert. The single job of this screen is to make
 * cancelling obvious and easy, over the lock screen, at 3am, one-handed.
 */
class AlertActivity : ComponentActivity() {

    companion object {
        /** Seconds left, driven by the service. */
        val remaining = MutableStateFlow(30)
        /** Set by the service when the countdown ends or is cancelled. */
        val dismiss = MutableStateFlow(false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Come up over the lock screen with the display on. Without this a
        // pocketed, locked phone gives no chance to cancel.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            (getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager)
                .requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val typeName = intent.getStringExtra(MonitorService.EXTRA_TYPE) ?: AlertType.MANUAL.name
        val type = runCatching { AlertType.valueOf(typeName) }.getOrDefault(AlertType.MANUAL)

        setContent {
            SeizureGuardTheme {
                val secs by remaining.collectAsStateWithLifecycle()
                val done by dismiss.collectAsStateWithLifecycle()
                if (done) finish()
                CountdownScreen(type, secs) {
                    MonitorService.cancel(this)
                    finish()
                }
            }
        }
    }

    /** Back button must not silently dismiss a pending alert. */
    override fun onBackPressed() = Unit
}

@Composable
private fun CountdownScreen(type: AlertType, seconds: Int, onCancel: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF7F0000))
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = type.label,
                color = Color.White,
                fontSize = 30.sp,
                fontWeight = FontWeight.Black,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Alerting Melissa in",
                color = Color(0xFFFFCDD2),
                fontSize = 18.sp,
                modifier = Modifier.padding(top = 24.dp),
            )
            Text(
                text = "$seconds",
                color = Color.White,
                fontSize = 120.sp,
                fontWeight = FontWeight.Black,
            )
            Text(
                text = "seconds",
                color = Color(0xFFFFCDD2),
                fontSize = 18.sp,
            )

            Button(
                onClick = onCancel,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.White,
                    contentColor = Color(0xFF7F0000),
                ),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .padding(top = 48.dp)
                    .fillMaxWidth()
                    .height(96.dp),
            ) {
                Text("I'M OK — CANCEL", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            }

            Text(
                text = "If you don't cancel, Melissa gets your location.",
                color = Color(0xFFFFCDD2),
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 20.dp),
            )
        }
    }
}
