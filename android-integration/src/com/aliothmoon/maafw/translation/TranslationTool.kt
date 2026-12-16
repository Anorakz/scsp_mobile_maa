package com.aliothmoon.maafw.translation

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aliothmoon.maafw.prism.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.aliothmoon.maafw.R
import com.aliothmoon.maafw.livetool.ManualLiveToolRow
import com.aliothmoon.maafw.runner.Anchor
import com.aliothmoon.maafw.runner.EngageResult
import com.aliothmoon.maafw.runner.HookOrder
import com.aliothmoon.maafw.runner.Release
import com.aliothmoon.maafw.runner.RunContext
import com.aliothmoon.maafw.runner.RunEnvHook
import com.aliothmoon.maafw.theme.MaaIcons
import dev.scsp.subtitles.CaptureService
import dev.scsp.subtitles.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

@Composable
fun TranslationToolsCard() {
    val context = LocalContext.current
    PrismHeading(stringResource(R.string.prism_tools))
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PrismTile(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            title = stringResource(R.string.scsp_translation),
            icon = MaaIcons.Language,
            description = stringResource(R.string.prism_offline),
            onClick = { context.startActivity(Intent(context, MainActivity::class.java)) },
        )
        ManualLiveToolRow(Modifier.weight(1f).fillMaxHeight())
    }
}

internal object TranslationRunHook : RunEnvHook {
    override val id = "scsp-translation"
    override val anchor = Anchor.BeforeDispatch
    override val order = HookOrder.COMPLETION_SCREENSHOT - 1
    override val gating = true

    // A rejected second launch must release only its own pause.
    private val leases = mutableSetOf<Any>()

    override suspend fun engage(ctx: RunContext): EngageResult {
        val resume = pause()
        return EngageResult.Engaged(Release { resume() })
    }

    suspend fun pause(): suspend () -> Unit {
        val lease = Any()
        try {
            withContext(Dispatchers.Main.immediate) {
                leases.add(lease)
                CaptureService.setAutomationPaused(true)
            }
        } catch (error: Throwable) {
            release(lease)
            throw error
        }
        return { release(lease) }
    }

    private suspend fun release(lease: Any) {
        withContext(Dispatchers.Main.immediate + NonCancellable) {
            if (leases.remove(lease) && leases.isEmpty()) CaptureService.setAutomationPaused(false)
        }
    }
}
