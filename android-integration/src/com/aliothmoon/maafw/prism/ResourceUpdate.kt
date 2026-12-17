package com.aliothmoon.maafw.prism

import android.content.Context
import android.content.pm.PackageManager
import android.util.Base64
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.aliothmoon.maafw.BuildConfig
import com.aliothmoon.maafw.project.*
import com.aliothmoon.maafw.runner.RunLauncher
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject
import org.koin.compose.koinInject
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.util.zip.ZipFile
import javax.net.ssl.HttpsURLConnection

private const val REPO = "Anorakz/scsp_mobile_maa"
private const val ZIP = "SCSP-MAA-resources.zip"
private const val REV = "agent/.resource-version"
private val updating = Mutex()
private val roots = listOf("LICENSE", "interface.json", "resource", "agent")

@Composable
fun ResourceUpdate() {
    val context = LocalContext.current.applicationContext
    val launcher = koinInject<RunLauncher>()
    val repo = koinInject<ProjectRepository>()
    val installer = koinInject<PiInstaller>()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    OutlinedButton(enabled = !busy, onClick = {
        scope.launch {
            if (!updating.tryLock()) return@launch
            busy = true
            status = "正在检查 GitHub 资源"
            try {
                val update = withContext(Dispatchers.IO) { fetch(context, installer.installedDir()) }
                if (update == null) status = "任务资源已是最新版本"
                else {
                    status = "资源已验签，等待任务结束"
                    launcher.whenIdle {
                        withContext(Dispatchers.IO + NonCancellable) {
                            applyUpdate(installer.installedDir(), update, repo)
                        }
                    }
                    status = "已更新任务资源 · " + update.tag
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                timber.log.Timber.e(e, "PI update failed")
                status = "资源更新失败 · " + (e.message ?: e.javaClass.simpleName).take(100)
            } finally {
                updating.unlock()
                busy = false
            }
        }
    }) { Text(if (busy) "检查资源中…" else "检查并更新任务资源") }
    if (status.isNotEmpty()) Text(status)
}

private data class Update(val tag: String, val file: File)

private fun download(url: String, limit: Int): ByteArray {
    val conn = URL(url).openConnection() as HttpsURLConnection
    try {
        conn.connectTimeout = 12000
        conn.readTimeout = 30000
        conn.useCaches = false
        conn.setRequestProperty("User-Agent", "SCSP-MAA")
        check(conn.responseCode == 200) { "GitHub HTTP " + conn.responseCode }
        return conn.inputStream.use { source ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(65536)
            while (true) {
                val n = source.read(buffer)
                if (n < 0) break
                check(out.size() + n <= limit) { "文件过大" }
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
    } finally { conn.disconnect() }
}

private fun fetch(context: Context, root: File): Update? {
    val prefix = "pi-" + BuildConfig.VERSION_CODE + "-"
    val api = "https://api.github.com/repos/$REPO/releases?per_page=100"
    val list = JSONArray(download(api, 4 shl 20).decodeToString())
    val current = root.resolve(REV).takeIf { it.exists() }?.readText()?.toIntOrNull() ?: 0
    val (number, release) = (0 until list.length()).mapNotNull {
        val item = list.getJSONObject(it)
        val tag = item.getString("tag_name")
        if (!tag.startsWith(prefix) || item.optBoolean("draft")) return@mapNotNull null
        val n = tag.removePrefix(prefix).toIntOrNull() ?: return@mapNotNull null
        if (n > current) n to item else null
    }.maxByOrNull { it.first } ?: return null
    val tag = prefix + number
    val assets = release.getJSONArray("assets")
    val asset = (0 until assets.length()).map { assets.getJSONObject(it) }.single { it.getString("name") == ZIP }
    val data = download("https://github.com/$REPO/releases/download/$tag/$ZIP", 48 shl 20)
    val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    check(asset.getString("digest") == "sha256:$hash") { "资源校验失败" }
    val cert = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        .signingInfo!!.apkContentsSigners.single().toByteArray()
    val verifier = Signature.getInstance("SHA256withRSA")
    verifier.initVerify(CertificateFactory.getInstance("X.509").generateCertificate(cert.inputStream()))
    verifier.update("$tag:$hash".toByteArray())
    val signature = release.getString("body").lineSequence().first { it.startsWith("signature:") }.substringAfter(':')
    check(verifier.verify(Base64.decode(signature, Base64.DEFAULT))) { "资源签名不匹配" }
    return Update(tag, context.cacheDir.resolve("pi-update.zip").apply { writeBytes(data) })
}

private suspend fun applyUpdate(root: File, update: Update, repo: ProjectRepository) {
    val base = root.parentFile!!
    val stage = base.resolve("pi-stage")
    val backup = base.resolve("pi-backup")
    val marker = base.resolve(PiInstaller.PI_MARKER_NAME)
    val oldMarker = marker.readText()
    check(stage.deleteRecursively() && backup.deleteRecursively() && stage.mkdir() && backup.mkdir())
    try {
        ZipFile(update.file).use { zip ->
            var remaining = 128L shl 20
            for (entry in zip.entries()) {
                val name = entry.name.trimEnd('/')
                require(name.substringBefore('/') in roots && name.split('/').none { it in listOf("", ".", "..") })
                val file = stage.resolve(name)
                require(file.canonicalPath.startsWith(stage.canonicalPath + "/"))
                if (entry.isDirectory) continue
                require(entry.size in 0..remaining)
                remaining -= entry.size
                file.parentFile!!.mkdirs()
                check(file.createNewFile())
                zip.getInputStream(entry).use { src -> file.outputStream().use { src.copyTo(it) } }
            }
        }
        val pi = JSONObject(stage.resolve("interface.json").readText())
        check(pi.getString("name") == "ScspMaa" && pi.getInt("interface_version") == 2)
        check(stage.resolve("agent/main.py").isFile && stage.resolve("resource/pipeline").isDirectory)
        stage.resolve(REV).writeText(update.tag.substringAfterLast('-'))
        check(marker.delete())
        try {
            for (name in roots) {
                val dest = root.resolve(name)
                check(dest.renameTo(backup.resolve(name)) && stage.resolve(name).renameTo(dest))
            }
            marker.writeText(oldMarker)
            repo.reload()
            check(repo.state.value is ProjectState.Ready) { "加载失败，已回退" }
            PiUnpackGeneration.bump()
        } catch (e: Throwable) {
            marker.delete()
            for (name in roots) {
                val old = backup.resolve(name)
                if (old.exists()) {
                    val dest = root.resolve(name)
                    check(dest.deleteRecursively() && old.renameTo(dest))
                }
            }
            marker.writeText(oldMarker)
            repo.reload()
            throw e
        }
        backup.deleteRecursively()
    } finally {
        stage.deleteRecursively()
        update.file.delete()
    }
}
