package com.scheda.app.update

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.scheda.app.ui.components.SpringOverscrollProvider
import com.scheda.app.ui.theme.SchedaTheme
import com.scheda.app.ui.theme.ThemePrefsStore
import com.scheda.app.ui.theme.schedaM3Scheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 「点补丁文件唤起」的更新执行页（.schedaupd → 以 Scheda 打开）。
 *
 * 流程：解析容器 → 包名核对 → 当前已装 APK 哈希核对 → 流式合成 →
 *      结果哈希核对 → 拉起系统安装。任一步失败弹提示（回退装完整包），不损坏任何数据。
 */
class UpdateEntryActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val patchUri: Uri? = intent?.data
        setContent {
            // 根部统一换掉系统 overscroll：全部滚动容器使用自写弹性回弹，玻璃采样与内容同帧同步
            SpringOverscrollProvider {
                // 深色模式与主界面共用同一份偏好（v3.13）；这一页本来就包着 MaterialTheme，深色下换成深色 scheme
                val themePrefs = remember { ThemePrefsStore(applicationContext) }
                SchedaTheme(prefs = themePrefs) {
                    MaterialTheme(colorScheme = schedaM3Scheme()) {
                        Surface(modifier = Modifier.fillMaxSize()) {
                            var working by remember { mutableStateOf(true) }
                            var message by remember { mutableStateOf<String?>(null) }

                            LaunchedEffect(Unit) {
                                if (patchUri == null) {
                                    working = false
                                    message = "没有读到补丁文件，请改用完整包安装。"
                                    return@LaunchedEffect
                                }
                                // runUpdate 只在 IO 线程算，状态写回主线程（LaunchedEffect 本身在主线程）
                                when (val result = withContext(Dispatchers.IO) { runUpdate(patchUri) }) {
                                    is UpdateResult.Success -> {
                                        val err = launchInstall(result.apk)
                                        if (err != null) {
                                            message = err
                                            working = false
                                        }
                                    }
                                    is UpdateResult.Failure -> {
                                        message = result.message
                                        working = false
                                    }
                                }
                            }

                            if (working) {
                                Column(
                                    modifier = Modifier.fillMaxSize().padding(32.dp),
                                    verticalArrangement = Arrangement.Center,
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    CircularProgressIndicator()
                                    Spacer(Modifier.height(20.dp))
                                    Text("正在合成新版本…", fontSize = 15.sp, textAlign = TextAlign.Center)
                                }
                            } else {
                                AlertDialog(
                                    onDismissRequest = { finish() },
                                    title = { Text("软件更新") },
                                    text = { Text(message ?: "未知状态", fontSize = 14.sp) },
                                    confirmButton = {
                                        TextButton(onClick = { finish() }) { Text("知道了") }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private sealed interface UpdateResult {
        data class Success(val apk: File) : UpdateResult
        data class Failure(val message: String) : UpdateResult
    }

    /** 计算在 IO 线程执行，只返回结果不写状态。 */
    private fun runUpdate(uri: Uri): UpdateResult = try {
        val container = contentResolver.openInputStream(uri)?.use { UpdatePatch.readContainer(it) }
            ?: throw PatchException("打不开补丁文件")
        val meta = container.meta

        if (meta.pkg != packageName) {
            throw PatchException("这是 ${meta.pkg} 的更新包，不适用于本应用。请改用完整包安装。")
        }

        val currentApk = File(applicationInfo.sourceDir)
        val currentSha = UpdatePatch.sha256(currentApk)
        // 综合补丁按当前 APK 哈希自动挑对应旧版的补丁体；单基底补丁走同一段代码
        val body = container.bodyFor(currentSha) ?: run {
            val supported = container.sourceVersions.joinToString(" / ").ifEmpty { "未知版本" }
            throw PatchException(
                "当前版本（${currentVersionName()}）不在补丁适用范围内，\n" +
                    "本补丁适用于：$supported，\n" +
                    "请改用完整包安装。"
            )
        }

        val outFile = File(filesDir, "update/new.apk")
        if (outFile.exists()) outFile.delete()
        val newSha = UpdatePatch.apply(currentApk, body, outFile)

        if (newSha != meta.toSha256) {
            outFile.delete()
            throw PatchException("合成结果校验未通过，请改用完整包安装。")
        }
        UpdateResult.Success(outFile)
    } catch (e: PatchException) {
        UpdateResult.Failure(e.message ?: "补丁文件不可用，请改用完整包安装。")
    } catch (e: OutOfMemoryError) {
        UpdateResult.Failure("内存不足，合成失败。\n请改用完整包安装。")
    } catch (e: Exception) {
        UpdateResult.Failure("更新失败：${e.javaClass.simpleName}\n请改用完整包安装。")
    }

    /** 拉起系统安装；返回 null = 已拉起，非 null = 失败提示文案。 */
    private fun launchInstall(newApk: File): String? = try {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", newApk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
        finish()
        null
    } catch (e: Exception) {
        "无法拉起安装（缺「安装未知应用」权限）。\n请到设置授权，或改用完整包安装。"
    }

    private fun currentVersionName(): String = try {
        @Suppress("DEPRECATION")
        packageManager.getPackageInfo(packageName, 0).versionName ?: "未知版本"
    } catch (e: PackageManager.NameNotFoundException) {
        "未知版本"
    }
}
