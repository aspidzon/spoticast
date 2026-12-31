package dev.spoticast.app.ui.screensaver

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.spoticast.app.R
import dev.spoticast.app.ui.components.spoticastSafeArea
import dev.spoticast.app.ui.theme.SpotifyGreen
import dev.spoticast.app.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val PIXEL_SHIFTS = arrayOf(
    0 to 0,
    10 to -8,
    -12 to 6,
    8 to 10,
    -8 to -10,
)

@Composable
fun ScreensaverOverlay(
    deviceName: String,
    oledBlack: Boolean,
    isConnected: Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentLocale = context.resources.configuration.locales[0] ?: Locale.getDefault()

    val timeFormat = remember(currentLocale) { SimpleDateFormat("HH:mm", currentLocale) }
    val dateFormat = remember(currentLocale) {
        val pattern = if (currentLocale.language.startsWith("es")) "EEEE, d 'de' MMMM" else "EEEE, MMMM d"
        SimpleDateFormat(pattern, currentLocale)
    }

    var timeText by remember(currentLocale) { mutableStateOf(timeFormat.format(Date())) }
    var dateText by remember(currentLocale) { mutableStateOf(dateFormat.format(Date())) }
    var shiftStep by remember { mutableIntStateOf(0) }

    // Sleep directly until the next minute boundary (1 wakeup/min instead of 60/min),
    // and pause completely when the screen turns off (0 wakeups while stopped).
    LaunchedEffect(currentLocale, lifecycleOwner) {
        val reusableDate = Date()
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var firstTick = true
            while (true) {
                val now = System.currentTimeMillis()
                reusableDate.time = now
                timeText = timeFormat.format(reusableDate)
                dateText = dateFormat.format(reusableDate)
                if (!firstTick) {
                    shiftStep = (shiftStep + 1) % PIXEL_SHIFTS.size
                }
                firstTick = false
                val msUntilNextMinute = (60_000L - (now % 60_000L)) + 50L
                delay(msUntilNextMinute)
            }
        }
    }

    val (dx, dy) = PIXEL_SHIFTS[shiftStep]
    val bgModifier = if (oledBlack) {
        Modifier.background(Color.Black)
    } else {
        Modifier.background(
            Brush.verticalGradient(
                listOf(Color(0xFF0A0F14), Color(0xFF050709)),
            ),
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(bgModifier)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .spoticastSafeArea(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.offset { IntOffset(dx.dp.roundToPx(), dy.dp.roundToPx()) },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = timeText,
                style = MaterialTheme.typography.displayLarge.copy(
                    fontSize = 104.sp,
                    fontWeight = FontWeight.ExtraLight,
                    letterSpacing = (-3).sp,
                ),
                color = if (oledBlack) Color.White.copy(alpha = 0.78f) else Color.White.copy(alpha = 0.92f),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = dateText.replaceFirstChar { it.uppercase(currentLocale) },
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Normal),
                color = TextSecondary.copy(alpha = 0.7f),
            )
            Spacer(Modifier.height(22.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (isConnected) SpotifyGreen.copy(alpha = 0.7f) else TextSecondary.copy(alpha = 0.4f)),
                )
                Text(
                    text = stringResource(R.string.screensaver_hint, deviceName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary.copy(alpha = 0.5f),
                )
            }
        }
    }
}
