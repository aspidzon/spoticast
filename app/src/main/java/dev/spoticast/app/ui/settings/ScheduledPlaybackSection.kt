package dev.spoticast.app.ui.settings

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.AlarmOff
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import dev.spoticast.app.R
import dev.spoticast.app.SpoticastApp
import dev.spoticast.app.data.AppSettings
import dev.spoticast.app.scheduler.ScheduleEvent
import dev.spoticast.app.scheduler.ScheduledPlayback
import dev.spoticast.app.scheduler.ScheduledTimeCalculator
import dev.spoticast.app.scheduler.SpotifyTrackCandidate
import dev.spoticast.app.scheduler.TrackSearchResult
import dev.spoticast.app.service.ServiceStateHolder
import dev.spoticast.app.service.SoloistService
import dev.spoticast.app.ui.components.performButtonClickHaptic
import dev.spoticast.app.ui.theme.DangerRed
import dev.spoticast.app.ui.theme.SpotifyGreen
import dev.spoticast.app.ui.theme.SurfaceCard
import dev.spoticast.app.ui.theme.TextPrimary
import dev.spoticast.app.ui.theme.TextSecondary
import dev.spoticast.app.ui.theme.WarningAmber
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

private const val SPOTIFY_DASHBOARD_URL = "https://developer.spotify.com/dashboard"

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScheduledPlaybackSectionContent(
    app: SpoticastApp,
    settings: AppSettings,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val uriHandler = LocalUriHandler.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val playback by ServiceStateHolder.playback.collectAsStateWithLifecycle()
    val queue by ServiceStateHolder.queue.collectAsStateWithLifecycle()
    val activeSchedule by ServiceStateHolder.scheduledPlayback.collectAsStateWithLifecycle()
    val lastEvent by ServiceStateHolder.lastScheduleEvent.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        ServiceStateHolder.commandClient?.requestQueue(limit = 10)
    }

    // Wall-clock ticker gated on STARTED so it never wakes the CPU when screen is off or Settings closed
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val now = System.currentTimeMillis()
                nowMs = now
                val waitMs = (1000L - (now % 1000L)).coerceIn(200L, 1000L)
                delay(waitMs)
            }
        }
    }

    var searchQuery by remember { mutableStateOf("") }
    var isSearching by remember { mutableStateOf(false) }
    var searchResults by remember { mutableStateOf<List<SpotifyTrackCandidate>>(emptyList()) }
    var searchAttempted by remember { mutableStateOf(false) }
    var searchNeedsCreds by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var showQueuePicker by remember { mutableStateOf(false) }

    var selectedTrack by remember {
        mutableStateOf(
            activeSchedule?.let {
                SpotifyTrackCandidate(
                    uri = it.trackUri,
                    title = it.title,
                    artist = it.artist,
                    coverUrl = it.coverUrl,
                )
            },
        )
    }

    var targetHour by remember { mutableIntStateOf(activeSchedule?.hour ?: 0) }
    var targetMinute by remember { mutableIntStateOf(activeSchedule?.minute ?: 0) }
    var targetSecond by remember { mutableIntStateOf(activeSchedule?.second ?: 0) }
    var customVolumeEnabled by remember { mutableStateOf(activeSchedule?.targetVolume != null) }
    var targetVolume by remember {
        mutableIntStateOf((activeSchedule?.targetVolume ?: playback.volume).coerceIn(0, 100))
    }

    var showCredsDialog by remember { mutableStateOf(false) }
    var clientIdDraft by remember { mutableStateOf("") }
    var clientSecretDraft by remember { mutableStateOf("") }

    fun executeSearch(rawQuery: String) {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty() || isSearching) return
        keyboard?.hide()
        scope.launch {
            isSearching = true
            searchAttempted = true
            searchNeedsCreds = false
            searchError = null
            when (
                val result = app.trackSearchClient.searchOrResolve(
                    query = trimmed,
                    clientId = app.preferences.getSpotifyClientId(),
                    clientSecret = app.preferences.getSpotifyClientSecret(),
                )
            ) {
                is TrackSearchResult.Results -> {
                    searchResults = result.tracks
                    if (result.tracks.size == 1 &&
                        (ScheduledTimeCalculator.extractSpotifyTrackId(trimmed) != null ||
                            ScheduledTimeCalculator.extractShortSpotifyUrl(trimmed) != null)
                    ) {
                        selectedTrack = result.tracks.first()
                    }
                }
                is TrackSearchResult.NeedsCredentials -> {
                    searchResults = emptyList()
                    searchNeedsCreds = true
                }
                is TrackSearchResult.Error -> {
                    searchResults = emptyList()
                    searchError = result.message
                }
            }
            isSearching = false
        }
    }

    Text(
        text = stringResource(R.string.settings_schedule_desc),
        style = MaterialTheme.typography.bodyMedium,
        color = TextSecondary,
    )

    // Active scheduled playback banner
    activeSchedule?.let { active ->
        val remainingMs = (active.targetEpochMs - nowMs).coerceAtLeast(0L)
        val isTmrw = ScheduledTimeCalculator.isTomorrow(active.targetEpochMs, nowMs)
        val formattedTime = ScheduledTimeCalculator.formatTimeHms(active.hour, active.minute, active.second)
        val dayLabel = stringResource(if (isTmrw) R.string.schedule_day_tomorrow else R.string.schedule_day_today)

        Surface(
            color = SpotifyGreen.copy(alpha = 0.12f),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, SpotifyGreen.copy(alpha = 0.36f), RoundedCornerShape(20.dp)),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TrackArtworkThumb(url = active.coverUrl, size = 48.dp, cornerRadius = 12.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = active.title,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (active.artist.isNotBlank()) {
                            Text(
                                text = active.artist,
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        val activeVolumeBadge = active.targetVolume?.let { vol ->
                            stringResource(R.string.schedule_volume_badge, vol)
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                Icons.Rounded.Alarm,
                                contentDescription = null,
                                tint = SpotifyGreen,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = if (activeVolumeBadge != null) {
                                    "$dayLabel · $formattedTime · $activeVolumeBadge"
                                } else {
                                    "$dayLabel · $formattedTime"
                                },
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = SpotifyGreen,
                            )
                        }
                        Text(
                            text = stringResource(
                                R.string.schedule_countdown_label,
                                ScheduledTimeCalculator.formatCountdown(remainingMs),
                            ),
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum",
                            ),
                            color = TextPrimary,
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            performButtonClickHaptic(context)
                            SoloistService.cancelScheduledPlayback(context)
                            Toast.makeText(
                                context,
                                context.getString(R.string.schedule_cancelled_toast),
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                        shape = CircleShape,
                    ) {
                        Icon(Icons.Rounded.AlarmOff, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.common_cancel))
                    }
                }
            }
        }
    }

    // Recent fire/error feedback banner (auto-dismissible)
    when (val ev = lastEvent) {
        is ScheduleEvent.Fired -> {
            if (activeSchedule == null && nowMs - ev.firedAtMs < 60_000L) {
                Surface(
                    color = SpotifyGreen.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(18.dp))
                        Text(
                            text = stringResource(R.string.schedule_fired_banner, ev.title),
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextPrimary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
        is ScheduleEvent.Failed -> {
            if (activeSchedule == null && nowMs - ev.failedAtMs < 60_000L) {
                Surface(
                    color = DangerRed.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = DangerRed, modifier = Modifier.size(18.dp))
                        Text(
                            text = stringResource(R.string.schedule_failed_banner, ev.title, ev.reason),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFFFFB4AB),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
        null -> Unit
    }

    // Track search / link input
    OutlinedTextField(
        value = searchQuery,
        onValueChange = {
            searchQuery = it
            if (it.isBlank()) {
                searchAttempted = false
                searchNeedsCreds = false
                searchError = null
                searchResults = emptyList()
            }
        },
        label = { Text(stringResource(R.string.schedule_search_label)) },
        placeholder = { Text(stringResource(R.string.schedule_search_placeholder)) },
        singleLine = true,
        shape = RoundedCornerShape(18.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { executeSearch(searchQuery) }),
        trailingIcon = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isSearching) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 12.dp).size(18.dp),
                        strokeWidth = 2.dp,
                        color = SpotifyGreen,
                    )
                } else {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                searchQuery = ""
                                searchResults = emptyList()
                                searchAttempted = false
                                searchNeedsCreds = false
                                searchError = null
                            },
                        ) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.common_cancel),
                                tint = TextSecondary,
                            )
                        }
                        IconButton(
                            onClick = {
                                performButtonClickHaptic(context)
                                executeSearch(searchQuery)
                            },
                        ) {
                            Icon(
                                Icons.Rounded.Search,
                                contentDescription = stringResource(R.string.schedule_search_action),
                                tint = SpotifyGreen,
                            )
                        }
                    } else {
                        IconButton(
                            onClick = {
                                performButtonClickHaptic(context)
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val pasted = cm?.primaryClip?.takeIf { it.itemCount > 0 }
                                    ?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                                if (pasted.isNotBlank()) {
                                    searchQuery = pasted
                                    executeSearch(pasted)
                                } else {
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.schedule_clipboard_empty),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                        ) {
                            Icon(
                                Icons.Rounded.ContentPaste,
                                contentDescription = stringResource(R.string.schedule_paste_link),
                                tint = TextSecondary,
                            )
                        }
                    }
                }
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )

    // Quick-pick actions: Current track, Queue, Search API setup
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (playback.hasTrack && playback.trackUri.startsWith("spotify:track:")) {
            FilterChip(
                selected = selectedTrack?.uri == playback.trackUri,
                onClick = {
                    performButtonClickHaptic(context)
                    selectedTrack = SpotifyTrackCandidate(
                        uri = playback.trackUri,
                        title = playback.title,
                        artist = playback.artist,
                        album = playback.album,
                        coverUrl = playback.coverUrl,
                        durationMs = playback.durationMs,
                    )
                },
                shape = CircleShape,
                leadingIcon = {
                    Icon(Icons.Rounded.MusicNote, contentDescription = null, modifier = Modifier.size(16.dp))
                },
                label = { Text(stringResource(R.string.schedule_use_current)) },
            )
        }

        if (queue.isNotEmpty()) {
            FilterChip(
                selected = showQueuePicker,
                onClick = {
                    performButtonClickHaptic(context)
                    showQueuePicker = !showQueuePicker
                },
                shape = CircleShape,
                leadingIcon = {
                    Icon(Icons.Rounded.QueueMusic, contentDescription = null, modifier = Modifier.size(16.dp))
                },
                label = { Text(stringResource(R.string.schedule_queue_chip, queue.size)) },
            )
        }

        FilterChip(
            selected = settings.hasSearchCredentials,
            onClick = {
                performButtonClickHaptic(context)
                clientIdDraft = app.preferences.getSpotifyClientId().orEmpty()
                clientSecretDraft = ""
                showCredsDialog = true
            },
            shape = CircleShape,
            leadingIcon = {
                Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(16.dp))
            },
            label = {
                Text(
                    stringResource(
                        if (settings.hasSearchCredentials) {
                            R.string.schedule_search_api_ready
                        } else {
                            R.string.schedule_search_api_setup
                        },
                    ),
                )
            },
        )
    }

    // Inline Soloist queue picker
    if (showQueuePicker && queue.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            queue.take(6).forEach { entity ->
                val candidate = SpotifyTrackCandidate(
                    uri = entity.uri,
                    title = entity.displayName,
                    artist = entity.artistsLabel,
                    album = entity.albumName,
                    coverUrl = entity.bestCoverUrl,
                    durationMs = entity.durationMs,
                )
                TrackResultRow(
                    track = candidate,
                    selected = selectedTrack?.uri == candidate.uri,
                    onClick = {
                        performButtonClickHaptic(context)
                        selectedTrack = candidate
                        showQueuePicker = false
                    },
                )
            }
        }
    }

    // Search feedback states
    if (searchNeedsCreds) {
        Surface(
            color = WarningAmber.copy(alpha = 0.12f),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, WarningAmber.copy(alpha = 0.35f), RoundedCornerShape(18.dp)),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.schedule_needs_creds_msg),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextPrimary,
                )
                Button(
                    onClick = {
                        performButtonClickHaptic(context)
                        clientIdDraft = app.preferences.getSpotifyClientId().orEmpty()
                        clientSecretDraft = ""
                        showCredsDialog = true
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                    shape = CircleShape,
                ) {
                    Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.schedule_configure_search_btn))
                }
            }
        }
    } else if (searchError != null) {
        Surface(
            color = DangerRed.copy(alpha = 0.12f),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = searchError.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFFFB4AB),
                )
                OutlinedButton(
                    onClick = {
                        performButtonClickHaptic(context)
                        executeSearch(searchQuery)
                    },
                    shape = CircleShape,
                ) {
                    Text(stringResource(R.string.common_retry))
                }
            }
        }
    } else if (searchResults.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            searchResults.take(6).forEach { candidate ->
                TrackResultRow(
                    track = candidate,
                    selected = selectedTrack?.uri == candidate.uri,
                    onClick = {
                        performButtonClickHaptic(context)
                        selectedTrack = candidate
                        searchResults = emptyList()
                        searchAttempted = false
                    },
                )
            }
        }
    } else if (searchAttempted && !isSearching) {
        Text(
            text = stringResource(R.string.schedule_no_results, searchQuery.trim()),
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary,
        )
    }

    // Selected track preview pill
    selectedTrack?.let { chosen ->
        Surface(
            color = Color(0xFF101218),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(18.dp)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TrackArtworkThumb(url = chosen.coverUrl, size = 44.dp, cornerRadius = 10.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.schedule_selected_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = SpotifyGreen,
                    )
                    Text(
                        text = chosen.title,
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (chosen.artist.isNotBlank()) {
                        Text(
                            text = chosen.artist,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(
                    onClick = {
                        performButtonClickHaptic(context)
                        selectedTrack = null
                    },
                ) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.common_cancel),
                        tint = TextSecondary,
                    )
                }
            }
        }
    }

    // Exact HH : MM : SS Time Picker
    Text(
        text = stringResource(R.string.schedule_time_title),
        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
        color = TextPrimary,
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TimeUnitStepper(
            label = stringResource(R.string.schedule_unit_hour),
            value = targetHour,
            maxValue = 23,
            onValueChange = { targetHour = it },
            onStepHaptic = { performButtonClickHaptic(context) },
            modifier = Modifier.weight(1f),
        )
        Text(
            text = ":",
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = TextSecondary,
        )
        TimeUnitStepper(
            label = stringResource(R.string.schedule_unit_min),
            value = targetMinute,
            maxValue = 59,
            onValueChange = { targetMinute = it },
            onStepHaptic = { performButtonClickHaptic(context) },
            modifier = Modifier.weight(1f),
        )
        Text(
            text = ":",
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = TextSecondary,
        )
        TimeUnitStepper(
            label = stringResource(R.string.schedule_unit_sec),
            value = targetSecond,
            maxValue = 59,
            onValueChange = { targetSecond = it },
            onStepHaptic = { performButtonClickHaptic(context) },
            modifier = Modifier.weight(1f),
        )
    }

    // Quick time presets (Midnight + quick test offsets)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        FilterChip(
            selected = targetHour == 0 && targetMinute == 0 && targetSecond == 0,
            onClick = {
                focusManager.clearFocus()
                performButtonClickHaptic(context)
                targetHour = 0
                targetMinute = 0
                targetSecond = 0
            },
            shape = CircleShape,
            label = { Text("00:00:00") },
        )
        listOf(
            10 to "+10s",
            60 to "+1m",
            300 to "+5m",
        ).forEach { (offsetSec, label) ->
            FilterChip(
                selected = false,
                onClick = {
                    focusManager.clearFocus()
                    performButtonClickHaptic(context)
                    val cal = Calendar.getInstance().apply {
                        timeInMillis = System.currentTimeMillis() + offsetSec * 1000L
                    }
                    targetHour = cal.get(Calendar.HOUR_OF_DAY)
                    targetMinute = cal.get(Calendar.MINUTE)
                    targetSecond = cal.get(Calendar.SECOND)
                },
                shape = CircleShape,
                label = { Text(label) },
            )
        }
    }

    // Optional target volume at playback start
    Surface(
        color = Color(0xFF101218),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(18.dp)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = when {
                            !customVolumeEnabled -> Icons.AutoMirrored.Rounded.VolumeUp
                            targetVolume == 0 -> Icons.AutoMirrored.Rounded.VolumeOff
                            targetVolume <= 45 -> Icons.AutoMirrored.Rounded.VolumeDown
                            else -> Icons.AutoMirrored.Rounded.VolumeUp
                        },
                        contentDescription = null,
                        tint = if (customVolumeEnabled) SpotifyGreen else TextSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.schedule_volume_title),
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                            color = TextPrimary,
                        )
                        Text(
                            text = if (customVolumeEnabled) {
                                stringResource(R.string.schedule_volume_custom_desc, targetVolume)
                            } else {
                                stringResource(R.string.schedule_volume_keep_desc)
                            },
                            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                            color = TextSecondary,
                        )
                    }
                }
                Switch(
                    checked = customVolumeEnabled,
                    onCheckedChange = { enabled ->
                        performButtonClickHaptic(context)
                        customVolumeEnabled = enabled
                    },
                    colors = SwitchDefaults.colors(checkedTrackColor = SpotifyGreen),
                )
            }

            if (customVolumeEnabled) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.VolumeDown,
                        contentDescription = null,
                        tint = TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Slider(
                        value = targetVolume.toFloat(),
                        valueRange = 0f..100f,
                        onValueChange = { v ->
                            val rounded = v.roundToInt().coerceIn(0, 100)
                            if (rounded != targetVolume) {
                                if ((rounded == 0 && targetVolume > 0) || (rounded == 100 && targetVolume < 100)) {
                                    performButtonClickHaptic(context)
                                }
                                targetVolume = rounded
                            }
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = SpotifyGreen,
                            activeTrackColor = SpotifyGreen,
                            inactiveTrackColor = Color.White.copy(alpha = 0.2f),
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = null,
                        tint = TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "${targetVolume}%",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = SpotifyGreen,
                        modifier = Modifier.width(42.dp),
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
    }

    // Live target summary
    val previewTargetEpochMs = ScheduledTimeCalculator.computeNextTriggerEpochMs(
        hour = targetHour,
        minute = targetMinute,
        second = targetSecond,
        nowEpochMs = nowMs,
    )
    val previewRemaining = (previewTargetEpochMs - nowMs).coerceAtLeast(0L)
    val previewIsTomorrow = ScheduledTimeCalculator.isTomorrow(previewTargetEpochMs, nowMs)
    val previewDay = stringResource(
        if (previewIsTomorrow) R.string.schedule_day_tomorrow else R.string.schedule_day_today,
    )
    val previewTimeStr = ScheduledTimeCalculator.formatTimeHms(targetHour, targetMinute, targetSecond)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            Icons.Rounded.Schedule,
            contentDescription = null,
            tint = TextSecondary,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = stringResource(
                R.string.schedule_preview_summary,
                previewDay.lowercase(Locale.getDefault()),
                previewTimeStr,
                ScheduledTimeCalculator.formatCountdown(previewRemaining),
            ),
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            color = TextSecondary,
        )
    }

    // Primary CTA
    Button(
        enabled = selectedTrack != null,
        onClick = {
            val chosen = selectedTrack ?: return@Button
            performButtonClickHaptic(context)
            val triggerMs = ScheduledTimeCalculator.computeNextTriggerEpochMs(
                hour = targetHour,
                minute = targetMinute,
                second = targetSecond,
            )
            val schedule = ScheduledPlayback(
                trackUri = chosen.uri,
                title = chosen.title,
                artist = chosen.artist,
                coverUrl = chosen.coverUrl,
                hour = targetHour,
                minute = targetMinute,
                second = targetSecond,
                targetEpochMs = triggerMs,
                targetVolume = if (customVolumeEnabled) targetVolume.coerceIn(0, 100) else null,
            )
            SoloistService.schedulePlayback(context, schedule)
            val hms = ScheduledTimeCalculator.formatTimeHms(targetHour, targetMinute, targetSecond)
            Toast.makeText(
                context,
                context.getString(R.string.schedule_saved_toast, chosen.title, hms),
                Toast.LENGTH_SHORT,
            ).show()
        },
        colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
        shape = CircleShape,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp),
    ) {
        Icon(Icons.Rounded.Alarm, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            text = stringResource(
                if (activeSchedule != null) R.string.schedule_btn_update else R.string.schedule_btn_arm,
            ),
            fontWeight = FontWeight.SemiBold,
        )
    }

    // Spotify Web API Credentials Dialog (optional, enables live catalog text search)
    if (showCredsDialog) {
        AlertDialog(
            onDismissRequest = { showCredsDialog = false },
            containerColor = SurfaceCard,
            shape = RoundedCornerShape(28.dp),
            title = { Text(stringResource(R.string.dialog_search_creds_title), color = TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.dialog_search_creds_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                    )
                    OutlinedButton(
                        onClick = {
                            performButtonClickHaptic(context)
                            runCatching { uriHandler.openUri(SPOTIFY_DASHBOARD_URL) }
                        },
                        shape = CircleShape,
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.dialog_search_creds_open_dashboard))
                    }
                    OutlinedTextField(
                        value = clientIdDraft,
                        onValueChange = { clientIdDraft = it },
                        label = { Text(stringResource(R.string.dialog_search_client_id)) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = clientSecretDraft,
                        onValueChange = { clientSecretDraft = it },
                        label = { Text(stringResource(R.string.dialog_search_client_secret)) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = clientIdDraft.trim().length >= 8 && clientSecretDraft.trim().length >= 8,
                    onClick = {
                        performButtonClickHaptic(context)
                        app.preferences.saveSpotifySearchCredentials(clientIdDraft, clientSecretDraft)
                        app.trackSearchClient.invalidateTokenCache()
                        showCredsDialog = false
                        searchNeedsCreds = false
                        Toast.makeText(
                            context,
                            context.getString(R.string.dialog_search_creds_saved),
                            Toast.LENGTH_SHORT,
                        ).show()
                        if (searchQuery.isNotBlank()) {
                            executeSearch(searchQuery)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                    shape = CircleShape,
                ) {
                    Text(stringResource(R.string.common_save))
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (settings.hasSearchCredentials) {
                        TextButton(
                            onClick = {
                                performButtonClickHaptic(context)
                                app.preferences.clearSpotifySearchCredentials()
                                app.trackSearchClient.invalidateTokenCache()
                                showCredsDialog = false
                            },
                        ) {
                            Text(stringResource(R.string.dialog_search_creds_clear), color = DangerRed)
                        }
                    }
                    TextButton(onClick = { showCredsDialog = false }) {
                        Text(stringResource(R.string.common_cancel), color = TextSecondary)
                    }
                }
            },
        )
    }
}

@Composable
private fun TimeUnitStepper(
    label: String,
    value: Int,
    maxValue: Int,
    onValueChange: (Int) -> Unit,
    onStepHaptic: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    var isFocused by remember { mutableStateOf(false) }
    var draftText by remember { mutableStateOf(String.format(Locale.US, "%02d", value)) }

    LaunchedEffect(value, isFocused) {
        if (!isFocused) {
            draftText = String.format(Locale.US, "%02d", value)
        }
    }

    Surface(
        color = Color(0xFF101218),
        shape = RoundedCornerShape(18.dp),
        modifier = modifier.border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(18.dp)),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
            )
            IconButton(
                onClick = {
                    focusManager.clearFocus()
                    onStepHaptic()
                    val next = if (value >= maxValue) 0 else value + 1
                    draftText = String.format(Locale.US, "%02d", next)
                    onValueChange(next)
                },
                modifier = Modifier.size(40.dp),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, tint = TextPrimary)
            }
            BasicTextField(
                value = draftText,
                onValueChange = { raw ->
                    val onlyDigits = raw.filter(Char::isDigit)
                    val digits = if (onlyDigits.length > 2) onlyDigits.takeLast(2) else onlyDigits
                    draftText = digits
                    val parsed = digits.toIntOrNull()
                    if (parsed != null) {
                        val clamped = parsed.coerceIn(0, maxValue)
                        if (clamped != value) {
                            onValueChange(clamped)
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = { focusManager.clearFocus() },
                ),
                cursorBrush = SolidColor(SpotifyGreen),
                textStyle = MaterialTheme.typography.headlineMedium.copy(
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                    textAlign = TextAlign.Center,
                    fontFeatureSettings = "tnum",
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { state -> isFocused = state.isFocused },
            )
            IconButton(
                onClick = {
                    focusManager.clearFocus()
                    onStepHaptic()
                    val prev = if (value <= 0) maxValue else value - 1
                    draftText = String.format(Locale.US, "%02d", prev)
                    onValueChange(prev)
                },
                modifier = Modifier.size(40.dp),
            ) {
                Icon(Icons.Rounded.Remove, contentDescription = null, tint = TextPrimary)
            }
        }
    }
}

@Composable
private fun TrackResultRow(
    track: SpotifyTrackCandidate,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val bgColor = if (selected) SpotifyGreen.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.04f)
    val borderColor = if (selected) SpotifyGreen.copy(alpha = 0.50f) else Color.White.copy(alpha = 0.06f)
    Surface(
        color = bgColor,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TrackArtworkThumb(url = track.coverUrl, size = 42.dp, cornerRadius = 10.dp)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = if (selected) SpotifyGreen else TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (track.artist.isNotBlank()) {
                    Text(
                        text = track.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (track.durationMs > 0L) {
                Text(
                    text = formatTrackLength(track.durationMs),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = TextSecondary,
                )
            }
            if (selected) {
                Icon(
                    Icons.Rounded.Check,
                    contentDescription = null,
                    tint = SpotifyGreen,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun TrackArtworkThumb(
    url: String?,
    size: Dp,
    cornerRadius: Dp,
) {
    val context = LocalContext.current
    var bitmap by remember(url) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(url) {
        if (url.isNullOrBlank()) {
            bitmap = null
            return@LaunchedEffect
        }
        val req = ImageRequest.Builder(context)
            .data(url)
            .size(128)
            .allowHardware(false)
            .allowRgb565(true)
            .build()
        val result = context.imageLoader.execute(req)
        bitmap = if (result is SuccessResult) {
            result.drawable.toBitmap().asImageBitmap()
        } else {
            null
        }
    }

    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.08f)),
        contentAlignment = Alignment.Center,
    ) {
        val loaded = bitmap
        if (loaded != null) {
            Image(
                bitmap = loaded,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = TextSecondary,
                modifier = Modifier.size(size * 0.45f),
            )
        }
    }
}

private fun formatTrackLength(durationMs: Long): String {
    val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}
