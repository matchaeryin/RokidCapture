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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import com.rokid.capture.ui.design.BareKeyGuide
import com.rokid.capture.ui.design.BareScreenLayout
import com.rokid.capture.ui.design.BareStatusIndicator
import com.rokid.capture.ui.design.GlassesDisplayFrame
import com.rokid.capture.ui.theme.CaptureTheme
import com.rokid.capture.ui.theme.NeonGreen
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

    // 极简状态指示：仅右上角一个圆点 + 状态文字，其余区域完全空白。
    // 录制中红点，其余状态绿点。
    val (statusText, statusDotColor) = when (state) {
        is CaptureState.Running -> "正在录制" to Color.Red
        is CaptureState.Preparing -> "准备中" to NeonGreen
        is CaptureState.Error -> "采集失败" to NeonGreen
        is CaptureState.AutoStopped -> "已自动归档" to NeonGreen
        CaptureState.Idle -> when {
            !permissionGranted -> "需要权限" to NeonGreen
            !hasFilesAccess -> "需要文件权限" to NeonGreen
            else -> "等待开始" to NeonGreen
        }
    }

    BareScreenLayout(
        title = "",
        subtitle = null,
        keyGuide = BareKeyGuide(),
        leftHeader = {
            BareBatteryIndicator(level = batteryLevel, charging = isCharging)
        },
        rightHeader = {
            BareStatusIndicator(text = statusText, dotColor = statusDotColor)
        },
        drawSafeAreaFrame = false,
        drawContentFrame = false,
    ) {
        // 中央视野完全空白：不影响佩戴者正常观察事物
    }
}
