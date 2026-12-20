package com.xfiles.feature.tools

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.xfiles.design.EzTopBar

@androidx.annotation.OptIn(ExperimentalGetImage::class)
@Composable
fun CodeScanner(onBack: () -> Unit, active: Boolean) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var permitted by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permitted = it }
    var result by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        permitted = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }
    if (!active) return
    Column(Modifier.fillMaxSize()) {
        EzTopBar("QR and barcode scanner", onBack, backLabel = "Back to library")
        Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val code = result
            when {
                !permitted -> {
                    Text("Allow camera access to scan codes on this device. No pictures are saved.")
                    Button(onClick = { ask.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
                    androidx.compose.material3.TextButton(onClick = {
                        settings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                    }) { Text("Open app settings") }
                }
                failed -> {
                    Text("Could not scan. Check camera access and try again.")
                    Button(onClick = { failed = false }) { Text("Try again") }
                }
                code != null -> {
                    Text("Scanned content")
                    SelectionContainer(Modifier.weight(1f).verticalScroll(rememberScrollState())) { Text(code) }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = {
                            context.getSystemService(ClipboardManager::class.java)?.let {
                                it.setPrimaryClip(ClipData.newPlainText("Code", code))
                                Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                            }
                        }) { Text("Copy") }
                        Button(onClick = { result = null }) { Text("Scan again") }
                    }
                }
                else -> {
                    Text("Center one code in the camera view. Links won’t open automatically.")
                    val preview = remember(context) { PreviewView(context) }
                    AndroidView({ preview }, Modifier.fillMaxWidth().weight(1f))
                    DisposableEffect(owner, preview) {
                        val camera = LifecycleCameraController(context)
                        val scanner = BarcodeScanning.getClient()
                        var attached = true
                        try {
                            camera.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
                            camera.setImageAnalysisAnalyzer(context.mainExecutor) { frame ->
                                val image = frame.image
                                if (image == null || !attached || result != null) {
                                    frame.close()
                                } else {
                                    try {
                                        scanner.process(InputImage.fromMediaImage(image, frame.imageInfo.rotationDegrees))
                                            .addOnCompleteListener { task ->
                                                frame.close()
                                                if (attached) {
                                                    if (task.isSuccessful) result = task.result.firstNotNullOfOrNull { it.rawValue }
                                                    else failed = true
                                                }
                                            }
                                    } catch (_: RuntimeException) {
                                        frame.close()
                                        failed = true
                                    }
                                }
                            }
                            preview.controller = camera
                            camera.bindToLifecycle(owner)
                            camera.initializationFuture.let { future ->
                                future.addListener({
                                    if (attached && runCatching { future.get() }.isFailure) failed = true
                                }, context.mainExecutor)
                            }
                        } catch (_: RuntimeException) {
                            failed = true
                        }
                        onDispose {
                            attached = false
                            camera.clearImageAnalysisAnalyzer()
                            camera.unbind()
                            preview.controller = null
                            scanner.close()
                        }
                    }
                }
            }
        }
    }
}
