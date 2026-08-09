package com.rokid.capture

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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.rokid.capture.ui.design.BareHeroText
import com.rokid.capture.ui.design.BareInfoBlock
import com.rokid.capture.ui.design.BareKeyGuide
import com.rokid.capture.ui.design.BareSavedPathBlock
import com.rokid.capture.ui.design.BareScreenLayout
import com.rokid.capture.ui.design.GlassesDisplayFrame
import com.rokid.capture.ui.theme.CaptureTheme
import com.rokid.capture.utils.BarePermissions
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private var keyDispatcher: BareGlassesInputDispatcher? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupFullscreen()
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
            else -> false
        }
    }

    // 根据状态决定 hero 文案
    val (heroText, heroHint) = when (state) {
        is CaptureState.Running -> {
            val s = state as CaptureState.Running
            "采集中" to "帧 ${s.frameCount} · 音频 ${s.audioBytes / 1024}KB"
        }
        is CaptureState.Preparing -> "准备中" to (state as CaptureState.Preparing).message
        is CaptureState.Error -> "采集失败" to (state as CaptureState.Error).message
        CaptureState.Idle -> when {
            !permissionGranted -> "需要权限" to "TouchPad 单击授权"
            !hasFilesAccess -> "需要文件权限" to "TouchPad 单击授权"
            else -> "相机就绪" to "TouchPad 单击开始"
        }
    }

    val keyGuide = when (state) {
        is CaptureState.Running -> BareKeyGuide(click = "停止采集")
        is CaptureState.Preparing -> BareKeyGuide()
        is CaptureState.Error -> BareKeyGuide(click = "重试")
        CaptureState.Idle -> when {
            !permissionGranted -> BareKeyGuide(click = "授予权限")
            !hasFilesAccess -> BareKeyGuide(click = "授予文件权限")
            else -> BareKeyGuide(click = "开始采集")
        }
    }

    val subtitle = when (state) {
        is CaptureState.Running -> "正在写入会话目录"
        is CaptureState.Preparing -> "初始化中"
        is CaptureState.Error -> "错误"
        CaptureState.Idle -> if (allReady) "就绪" else "等待权限"
    }

    BareScreenLayout(
        title = "采集",
        subtitle = subtitle,
        keyGuide = keyGuide,
    ) {
        BareHeroText(text = heroText, hint = heroHint)

        when (state) {
            is CaptureState.Running -> {
                val s = state as CaptureState.Running
                BareInfoBlock(
                    label = "采集状态",
                    lines = listOf(
                        "帧数：${s.frameCount}",
                        "音频：${s.audioBytes / 1024} KB",
                        "目录：${s.sessionDir.substringAfterLast('/')}",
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
                            "拍照：4fps · 720P · JPEG",
                            "录音：16kHz · 8通道原始 PCM",
                            "落盘：/sdcard/Pictures/bare_capture/",
                        ),
                    )
                }
            }
            else -> {}
        }
    }
}
