package com.aliothmoon.maafw.translation

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aliothmoon.maafw.R
import com.aliothmoon.maafw.prism.PrismHeading
import com.aliothmoon.maafw.theme.MaaFwTheme
import com.aliothmoon.maafw.theme.MaaIcons

abstract class TranslationPanel : ComponentActivity() {
    private var status by mutableStateOf("")
    private var startLabel by mutableStateOf("")
    private var canStart by mutableStateOf(false)
    private var running by mutableStateOf(false)

    protected fun updatePanel(label: String, enabled: Boolean, active: Boolean, message: String) {
        startLabel = label
        canStart = enabled
        running = active
        status = message
    }

    protected fun showPanel(start: Runnable, stop: Runnable) {
        enableEdgeToEdge()
        setContent {
            MaaFwTheme {
                val colors = MaterialTheme.colorScheme
                Surface(Modifier.fillMaxSize(), color = colors.background) {
                    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState())
                        .padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { finish() }) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
                            }
                            Text(stringResource(R.string.scsp_translation), style = MaterialTheme.typography.headlineSmall)
                        }
                        Surface(shape = MaterialTheme.shapes.large, color = colors.surface) {
                            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                Icon(MaaIcons.Language, null, Modifier.size(40.dp), tint = colors.primary)
                                PrismHeading(stringResource(R.string.prism_offline))
                                Text(status, color = colors.primary, style = MaterialTheme.typography.titleMedium)
                                Text("启动汉化时，请允许共享整个屏幕。MAA 会打开游戏，用本地词库翻译界面和剧情对白。",
                                    color = colors.onSurfaceVariant)
                                Text("运行自动任务时，汉化会暂停。任务结束后自动恢复。", color = colors.onSurfaceVariant)
                            }
                        }
                        Button(onClick = start::run, enabled = canStart, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                            Text(startLabel)
                        }
                        OutlinedButton(onClick = stop::run, enabled = running, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                            Text("停止汉化")
                        }
                    }
                }
            }
        }
    }
}
