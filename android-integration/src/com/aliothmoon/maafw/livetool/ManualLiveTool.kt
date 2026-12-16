package com.aliothmoon.maafw.livetool

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.size
import androidx.compose.material3.SwitchDefaults
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.aliothmoon.maafw.R
import com.aliothmoon.maafw.RemoteService
import com.aliothmoon.maafw.privileged.PrivilegedServicePort
import com.aliothmoon.maafw.translation.TranslationRunHook
import com.aliothmoon.maafw.prism.PrismTile
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import timber.log.Timber

@Composable
internal fun ManualLiveToolRow(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val connection = koinInject<PrivilegedServicePort>()
    val state by ManualLiveSession.state.collectAsState()
    val life by ManualLiveSession.life.collectAsState()
    val attempts by ManualLiveSession.attempts.collectAsState()
    var showDialog by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<Boolean?>(null) }
    val preferences = remember(context) { context.getSharedPreferences("manual_live", Context.MODE_PRIVATE) }
    var prepareEffects by remember { mutableStateOf(preferences.getBoolean("prepare_settings", true)) }
    var unplayed by remember { mutableStateOf(false) }
    var entry by remember { mutableStateOf(LiveEntry.NORMAL) }
    val active = ManualLiveState.active(state)
    val status = when (state) {
        ManualLiveState.CUP_WAITING -> R.string.scsp_live_cup_waiting
        ManualLiveState.CUP_RETRY -> R.string.scsp_live_cup_retry
        ManualLiveState.CUP_READY -> R.string.scsp_live_cup_ready
        ManualLiveState.WAITING -> R.string.scsp_live_waiting
        ManualLiveState.PREPARING -> R.string.scsp_live_preparing
        ManualLiveState.READY -> R.string.scsp_live_ready
        ManualLiveState.EFFECTS_FAILED -> R.string.scsp_live_effects_failed
        ManualLiveState.FRAME_RATE_FAILED -> R.string.scsp_live_frame_rate_failed
        ManualLiveState.PLAYING -> R.string.scsp_live_playing
        ManualLiveState.REVIEWING -> R.string.scsp_live_reviewing
        ManualLiveState.VERIFIED_CLEAR -> R.string.scsp_live_verified
        ManualLiveState.LOW_LIFE -> R.string.scsp_live_low_life
        ManualLiveState.NOT_CLEARED -> R.string.scsp_live_not_cleared
        ManualLiveState.REVIEW_UNAVAILABLE -> R.string.scsp_live_review_unavailable
        ManualLiveState.BATCH_SCANNING -> R.string.scsp_live_batch_scanning
        ManualLiveState.BATCH_COMPLETE -> R.string.scsp_live_batch_complete
        ManualLiveState.BATCH_BLOCKED -> R.string.scsp_live_batch_blocked
        ManualLiveState.BATCH_ZERO_LB -> R.string.scsp_live_batch_zero_lb
        ManualLiveState.ENDED -> R.string.scsp_live_ended
        ManualLiveState.STOPPED -> R.string.scsp_live_stopped
        ManualLiveState.TIMEOUT -> R.string.scsp_live_timeout
        ManualLiveState.FAILED -> R.string.scsp_live_failed
        ManualLiveState.BUSY -> R.string.scsp_live_busy
        else -> R.string.scsp_live_description
    }
    val summary = when (state) {
        ManualLiveState.VERIFIED_CLEAR, ManualLiveState.LOW_LIFE -> stringResource(status, "${life / 10}.${life % 10}")
        ManualLiveState.BATCH_COMPLETE -> stringResource(status, attempts)
        else -> stringResource(status)
    }
    PrismTile(
        modifier = modifier,
        live = true,
        title = stringResource(R.string.scsp_live_tool),
        icon = Icons.Rounded.GraphicEq,
        description = if (status == R.string.scsp_live_description) stringResource(R.string.prism_rhythm) else summary,
        onClick = {
            review = null
            entry = LiveEntry.NORMAL
            showDialog = true
        },
    )
    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Rounded.GraphicEq, null, tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.scsp_live_tool))
                }
            },
            text = {
                if (active) {
                    Text(summary)
                } else {
                    Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                        Column(Modifier.selectableGroup()) {
                            EntryChoice(
                                stringResource(R.string.scsp_live_normal), entry == LiveEntry.NORMAL,
                                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                            ) { entry = LiveEntry.NORMAL }
                            Text(stringResource(R.string.scsp_live_cup),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (option in listOf(LiveEntry.EXPERT, LiveEntry.MASTER)) {
                                    EntryChoice(
                                        option.name, entry == option, Modifier.weight(1f).padding(vertical = 6.dp),
                                    ) { entry = option }
                                }
                            }
                        }
                        Text(stringResource(when (entry) {
                            LiveEntry.EXPERT, LiveEntry.MASTER -> R.string.scsp_live_cup_instructions
                            LiveEntry.NORMAL -> if (unplayed) R.string.scsp_live_unplayed_instructions else R.string.scsp_live_instructions
                        }), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
                        if (entry == LiveEntry.NORMAL) {
                            LiveChoiceSwitch(R.string.scsp_live_unplayed, unplayed) { unplayed = it }
                        }
                        LiveChoiceSwitch(R.string.scsp_live_prepare_effects, prepareEffects) {
                            prepareEffects = it
                            preferences.edit().putBoolean("prepare_settings", it).apply()
                        }
                        if (entry == LiveEntry.NORMAL) for (choice in listOf(true, false)) {
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp).selectable(
                                    selected = review == choice,
                                    onClick = { review = choice },
                                    role = Role.RadioButton,
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = review == choice, onClick = null, modifier = Modifier.padding(end = 9.dp))
                                Text(stringResource(
                                    if (choice) R.string.scsp_live_review_on else R.string.scsp_live_review_off,
                                ))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = active || entry != LiveEntry.NORMAL || review != null,
                    onClick = {
                        showDialog = false
                        if (active) ManualLiveSession.stop()
                        else ManualLiveSession.start(
                            context, connection, review == true && entry == LiveEntry.NORMAL,
                            prepareEffects, unplayed && entry == LiveEntry.NORMAL, entry,
                        )
                    },
                ) {
                    Text(stringResource(if (active) R.string.scsp_live_stop else R.string.scsp_live_start))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun EntryChoice(label: String, selected: Boolean, modifier: Modifier, choose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) colors.primary else colors.surface,
        contentColor = if (selected) colors.onPrimary else colors.onSurface,
        border = BorderStroke(1.dp, if (selected) colors.primary else colors.onSurfaceVariant.copy(alpha = .4f)),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).selectable(selected, role = Role.RadioButton, onClick = choose),
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(16.dp))
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun LiveChoiceSwitch(label: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(label), Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null,
            colors = SwitchDefaults.colors(
                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                uncheckedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
            ),
        )
    }
}

private object ManualLiveSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val state = MutableStateFlow(ManualLiveState.IDLE)
    val life = MutableStateFlow(-1)
    val attempts = MutableStateFlow(0)
    private var remote: RemoteService? = null
    private var stopRequested = false

    fun start(context: Context, connection: PrivilegedServicePort, review: Boolean, effects: Boolean, unplayed: Boolean, entry: LiveEntry) {
        if (ManualLiveState.active(state.value)) return
        val app = context.applicationContext
        val game = app.packageManager.getLaunchIntentForPackage(SCSP_GAME)
        if (game == null) {
            state.value = ManualLiveState.FAILED
            return
        }
        stopRequested = false
        life.value = -1
        attempts.value = 0
        state.value = ManualLiveState.WAITING
        scope.launch {
            var resumeTranslation: (suspend () -> Unit)? = null
            try {
                val service = connection.useService { it }
                if (stopRequested) {
                    state.value = ManualLiveState.STOPPED
                    return@launch
                }
                resumeTranslation = TranslationRunHook.pause()
                val result = withContext(Dispatchers.IO) { service.startManualLive(review, effects, unplayed, entry.id) }
                if (!ManualLiveState.active(result)) {
                    state.value = result
                    return@launch
                }
                remote = service
                if (stopRequested) service.stopManualLive() else app.startActivity(game)
                do {
                    delay(350)
                    val status = withContext(Dispatchers.IO) { service.manualLiveStatus() }
                    if (status == ManualLiveState.VERIFIED_CLEAR || status == ManualLiveState.LOW_LIFE) {
                        life.value = withContext(Dispatchers.IO) { service.manualLiveLife() }
                    }
                    if (status == ManualLiveState.BATCH_COMPLETE) {
                        attempts.value = withContext(Dispatchers.IO) { service.manualLiveAttempts() }
                    }
                    state.value = status
                } while (ManualLiveState.active(status))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.w(error, "Manual Live tool")
                state.value = ManualLiveState.FAILED
            } finally {
                remote?.let { runCatching { it.stopManualLive() } }
                remote = null
                resumeTranslation?.invoke()
            }
        }
    }

    fun stop() {
        stopRequested = true
        remote?.let { runCatching { it.stopManualLive() } }
    }
}
