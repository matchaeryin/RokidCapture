package com.rokid.capture.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rokid.capture.media.CaptureCoordinator
import com.rokid.capture.media.CaptureState
import com.rokid.capture.utils.BarePermissions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class CaptureViewModel(app: Application) : AndroidViewModel(app) {
    private var coordinator: CaptureCoordinator? = null

    private val _permissionGranted = MutableStateFlow(false)
    val permissionGranted: StateFlow<Boolean> = _permissionGranted

    val state: StateFlow<CaptureState>?
        get() = coordinator?.state

    /** 电量 0~100，未启动时为 -1 */
    val batteryLevel: StateFlow<Int>?
        get() = coordinator?.batteryLevel

    val isCharging: StateFlow<Boolean>?
        get() = coordinator?.isCharging

    fun refreshPermission() {
        _permissionGranted.value = BarePermissions.hasCameraAndMic(getApplication())
    }

    fun onPermissionResult(granted: Boolean) {
        _permissionGranted.value = granted
    }

    fun ensureCoordinator(lifecycleOwner: androidx.lifecycle.LifecycleOwner) {
        if (coordinator == null) {
            coordinator = CaptureCoordinator(getApplication(), lifecycleOwner, viewModelScope).also {
                it.init()
            }
        }
    }

    fun start() {
        coordinator?.let { c -> viewModelScope.launch { c.start() } }
    }

    fun stop() = coordinator?.stop()

    override fun onCleared() {
        super.onCleared()
        coordinator?.let {
            it.stop()
            it.destroy()
        }
    }
}
