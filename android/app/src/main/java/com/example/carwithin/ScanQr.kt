@file:Suppress("DEPRECATION")

package com.example.carwithin

import android.Manifest
import androidx.compose.material.icons.outlined.Search
import android.graphics.ImageFormat
import android.hardware.Camera
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.*

internal fun decodePreview(data: ByteArray, w: Int, h: Int): String {
    val source = PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false)
    return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
}

@Composable
internal fun ScanQr(enabled: Boolean = true, preset: Boolean = false, onCode: (String) -> Unit) {
    var scanning by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        scanning = it
        problem = !it
    }
    val launch = { permission.launch(Manifest.permission.CAMERA) }
    if (preset) PresetAction("扫描预设二维码", androidx.compose.material.icons.Icons.Outlined.Search, launch)
    else TextButton(launch, enabled = enabled) { Text("相机扫码") }
    if (problem) Text("相机不可用，请检查权限或从图片读取。")
    if (!scanning) return
    val lifecycle = (LocalActivity.current as LifecycleOwner).lifecycle
    var active by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            active = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    AlertDialog(onDismissRequest = { scanning = false }, title = { Text("将二维码放入取景框") },
        confirmButton = { TextButton({ scanning = false }) { Text("取消") } },
        text = {
            if (active) {
                val scope = rememberCoroutineScope()
                var aspect by remember { mutableFloatStateOf(0.75f) }
                AndroidView(modifier = Modifier.fillMaxWidth().aspectRatio(aspect), factory = { ctx ->
                    SurfaceView(ctx).apply {
                        holder.addCallback(object : SurfaceHolder.Callback {
                            var camera: Camera? = null
                            override fun surfaceCreated(surface: SurfaceHolder) {
                                try {
                                    val info = Camera.CameraInfo()
                                    val id = (0 until Camera.getNumberOfCameras()).first {
                                        Camera.getCameraInfo(it, info)
                                        info.facing == Camera.CameraInfo.CAMERA_FACING_BACK
                                    }
                                    val cam = Camera.open(id)
                                    camera = cam
                                    val angle = (info.orientation - display.rotation * 90 + 360) % 360
                                    cam.setDisplayOrientation(angle)
                                    val params = cam.parameters
                                    val size = params.supportedPreviewSizes.minBy { kotlin.math.abs(it.width - 1280) }
                                    val w = size.width
                                    val h = size.height
                                    aspect = if (angle % 180 == 0) w.toFloat()/h else h.toFloat()/w
                                    params.setPreviewSize(w,h)
                                    params.previewFormat = ImageFormat.NV21
                                    if (Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE in params.supportedFocusModes)
                                        params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
                                    cam.parameters = params
                                    cam.setPreviewDisplay(surface)
                                    cam.startPreview()
                                    // One frame in flight. Never write camera images to disk.
                                    fun next() {
                                        if (camera !== cam || !active || !scanning) return
                                        cam.setOneShotPreviewCallback { bytes, _ ->
                                            scope.launch {
                                                val value = withContext(Dispatchers.Default) {
                                                    runCatching { decodePreview(bytes,w,h) }.getOrNull()
                                                }
                                                if (camera !== cam || !active || !scanning) return@launch
                                                if (value != null) {
                                                    scanning = false
                                                    onCode(value)
                                                } else {
                                                    delay(120)
                                                    next()
                                                }
                                            }
                                        }
                                    }
                                    next()
                                } catch (_: Exception) {
                                    surfaceDestroyed(surface)
                                    scanning = false
                                    problem = true
                                }
                            }
                            override fun surfaceChanged(surface: SurfaceHolder, format: Int, w: Int, h: Int) {}
                            override fun surfaceDestroyed(surface: SurfaceHolder) {
                                val old = camera
                                camera = null
                                old?.release()
                            }
                        })
                    }
                })
            }
        })
}
