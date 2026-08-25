package com.rokid.capture

import android.app.Activity
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rokid.capture.input.BareGlassesInputDispatcher
import com.rokid.capture.input.BareKeyEvent
import com.rokid.capture.input.LocalBareGlassesInputDispatcher
import com.rokid.capture.input.RegisterBareKeyHandler
import com.rokid.capture.input.rememberBareGlassesInputDispatcher
import com.rokid.capture.media.CaptureState
import com.rokid.capture.ui.CaptureViewModel
import com.rokid.capture.ui.design.BareBatteryIndicator
import com.rokid.capture.ui.design.BareInfoBlock
import com.rokid.capture.ui.design.BareKeyGuide
import com.rokid.capture.ui.design.BareRecordingIndicator
import com.rokid.capture.ui.design.BareSavedPathBlock
import com.rokid.capture.ui.design.BareScreenLayout
import com.rokid.capture.ui.design.BareTransientPrompt
import com.rokid.capture.ui.design.GlassesDisplayFrame
import com.rokid.capture.ui.theme.CaptureTheme
import com.rokid.capture.utils.BarePermissions
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private var keyDispatcher: BareGlassesInputDispatcher? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupFullscreen()
        dimScreenForGlasses()
        setContent {
            val context = LocalContext.current
            val dispatcher = rememberBareGlassesInputDispatcher(context)
            remember { keyDispatcher = dispatcher }
            CaptureTheme {
                CompositionLocalProvider(LocalBareGlassesInputDispatcher provides dispatcher) {
                    GlassesDisplayFrame {
                        CaptureScreen()
                    }
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            // 拦截 KEYCODE_ENTER，在 onKeyUp 中分发单击（避免长按时重复触发）
            KeyEvent.KEYCODE_ENTER -> return true
            KeyEvent.KEYCODE_BACK -> {
                keyDispatcher?.dispatchBackKey()
                return true
            }
            KeyEvent.KEYCODE_PROG_BLUE -> {
                keyDispatcher?.dispatchLongKey()
                return true
            }
            KeyEvent.KEYCODE_SETTINGS -> {
                // 拦截系统设置键
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        // TouchPad 单指单击：KEYCODE_ENTER 抬起且非重复事件
        if (keyCode == KeyEvent.KEYCODE_ENTER && event != null && event.repeatCount == 0) {
            keyDispatcher?.dispatchEnterKey()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onDestroy() {
        keyDispatcher?.unregister(applicationContext)
        keyDispatcher = null
        super.onDestroy()
    }

    private fun setupFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /** 眼镜 OLED 屏省电：亮度降至 30%。佩戴者通常室内/夜间使用，30% 足够。 */
    private fun dimScreenForGlasses() {
        window.attributes = window.attributes.apply {
            screenBrightness = 0.30f
        }
    }
}

@Composable
private fun CaptureScreen() {
    val vm: CaptureViewModel = viewModel()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(Unit) {
        vm.ensureCoordinator(lifecycleOwner)
        vm.refreshPermission()
    }

    val permissionGranted by vm.permissionGranted.collectAsState()
    val idleFallback = remember { MutableStateFlow<CaptureState>(CaptureState.Idle) }
    val state by (vm.state ?: idleFallback).collectAsState()

    // 电量与充电状态：未启动 coordinator 前为 -1/false
    val batteryFallback = remember { MutableStateFlow(-1) }
    val chargingFallback = remember { MutableStateFlow(false) }
    val batteryLevel by (vm.batteryLevel ?: batteryFallback).collectAsState()
    val isCharging by (vm.isCharging ?: chargingFallback).collectAsState()

    var hasFilesAccess by remember { mutableStateOf(BarePermissions.hasAllFilesAccess()) }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        vm.onPermissionResult(result.values.all { it })
    }

    LaunchedEffect(Unit) {
        if (!permissionGranted) {
            permLauncher.launch(
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            )
        }
    }

    val filesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { hasFilesAccess = BarePermissions.hasAllFilesAccess() }

    val allReady = permissionGranted && hasFilesAccess

    // TouchPad / 镜腿按键交互：单击切换采集状态
    RegisterBareKeyHandler { event ->
        when (event) {
            BareKeyEvent.Click -> {
                when (state) {
                    is CaptureState.Running -> { vm.stop(); true }
                    is CaptureState.AutoStopped -> { vm.start(); true }
                    is CaptureState.Error -> { vm.start(); true }
                    CaptureState.Idle -> when {
                        !permissionGranted -> {
                            permLauncher.launch(
                                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
                            )
                            true
                        }
                        !hasFilesAccess -> {
                            filesLauncher.launch(
                                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                                    data = Uri.parse("package:${context.packageName}")
                                }
                            )
                            true
                        }
                        else -> { vm.start(); true }
                    }
                    else -> false
                }
            }
            BareKeyEvent.DoubleClick -> {
                // 双击退出 APP；若正在采集先归档停止避免数据丢失
                if (state is CaptureState.Running) {
                    vm.stop()
                }
                (context as? Activity)?.finish()
                true
            }
            else -> false
        }
    }

    // 是否处于采集运行中（驱动右上角 "采集中 ●" 指示）
    val isRunning = state is CaptureState.Running

    // 居中瞬时提示文案：仅 Idle/Error/AutoStopped/Preparing 等状态切换瞬间显示，
    // Running 时不显示中央文字，避免长期遮挡佩戴者视野。
    // transientKey 随状态类型变化即触发 BareTransientPrompt 重新淡入再淡出。
    val transientKey: Any? = when (state) {
        is CaptureState.Running -> null  // 采集中不在中央显示文字
        is CaptureState.Preparing -> "preparing"
        is CaptureState.Error -> "error"
        is CaptureState.AutoStopped -> "autoStopped"
        CaptureState.Idle -> "idle"
    }
    val (transientText, transientHint) = when (state) {
        is CaptureState.Running -> "" to null
        is CaptureState.Preparing -> "准备中" to (state as CaptureState.Preparing).message
        is CaptureState.Error -> "采集失败" to (state as CaptureState.Error).message
        is CaptureState.AutoStopped -> "自动归档" to (state as CaptureState.AutoStopped).reason
        CaptureState.Idle -> when {
            !permissionGranted -> "需要权限" to "TouchPad 单击授权"
            !hasFilesAccess -> "需要文件权限" to "TouchPad 单击授权"
            else -> "相机就绪" to "TouchPad 单击开始"
        }
    }

    val keyGuide = when (state) {
        is CaptureState.Running -> BareKeyGuide(click = "停止采集", doubleClick = "退出 APP")
        is CaptureState.Preparing -> BareKeyGuide(doubleClick = "退出 APP")
        is CaptureState.AutoStopped -> BareKeyGuide(click = "开始采集", doubleClick = "退出 APP")
        is CaptureState.Error -> BareKeyGuide(click = "重试", doubleClick = "退出 APP")
        CaptureState.Idle -> when {
            !permissionGranted -> BareKeyGuide(click = "授予权限", doubleClick = "退出 APP")
            !hasFilesAccess -> BareKeyGuide(click = "授予文件权限", doubleClick = "退出 APP")
            else -> BareKeyGuide(click = "开始采集", doubleClick = "退出 APP")
        }
    }

    val subtitle = when (state) {
        is CaptureState.Running -> "正在写入会话目录"
        is CaptureState.Preparing -> "初始化中"
        is CaptureState.Error -> "错误"
        is CaptureState.AutoStopped -> "已归档"
        CaptureState.Idle -> if (allReady) "就绪" else "等待权限"
    }

    BareScreenLayout(
        title = "采集",
        subtitle = subtitle,
        keyGuide = keyGuide,
        leftHeader = {
            BareBatteryIndicator(level = batteryLevel, charging = isCharging)
        },
        rightHeader = {
            BareRecordingIndicator(active = isRunning)
        },
    ) {
        // 中央视野区：采集进行中保持空（仅依赖右上角指示）；
        // 其他状态切换时显示瞬时提示 3 秒后淡出。
        BareTransientPrompt(
            key = transientKey,
            text = transientText,
            hint = transientHint,
        )
        // 把采集信息沉到底部，给佩戴者留出上方清晰视野（不影响观察事物）
        Spacer(Modifier.weight(1f))

        when (state) {
            is CaptureState.Running -> {
                val s = state as CaptureState.Running
                BareInfoBlock(
                    label = "采集状态",
                    lines = listOf(
                        "帧数：${s.frameCount}",
                        "音频：${s.audioBytes / 1024} KB · 8kHz 单声道",
                        "目录：${s.sessionDir.substringAfterLast('/')}",
                    ),
                )
                BareSavedPathBlock(path = s.sessionDir)
            }
            is CaptureState.AutoStopped -> {
                val s = state as CaptureState.AutoStopped
                BareInfoBlock(
                    label = "已自动归档",
                    lines = listOf(
                        "原因：${s.reason}",
                        "目录：${s.sessionDir.substringAfterLast('/')}",
                        "TouchPad 单击可继续采集",
                    ),
                )
                BareSavedPathBlock(path = s.sessionDir)
            }
            is CaptureState.Error -> {
                BareInfoBlock(
                    label = "错误信息",
                    lines = listOf((state as CaptureState.Error).message),
                )
            }
            CaptureState.Idle -> {
                if (!allReady) {
                    BareInfoBlock(
                        label = "权限状态",
                        lines = buildList {
                            if (!permissionGranted) add("相机/麦克风：未授予")
                            if (!hasFilesAccess) add("文件访问：未授予")
                            add("TouchPad 单击授予权限")
                        },
                    )
                } else {
                    BareInfoBlock(
                        label = "采集说明",
                        lines = listOf(
                            "拍照：4fps · 480P · JPEG Q70",
                            "录音：8kHz · 单通道 · 通道0",
                            "落盘：/sdcard/Pictures/bare_capture/",
                            "电量<5% 自动归档停止",
                        ),
                    )
                }
            }
            else -> {}
        }
    }
}
