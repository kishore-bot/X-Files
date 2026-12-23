package com.xfiles.feature.tools

import com.xfiles.design.glassCard
import com.xfiles.design.PrimaryActionButton
import com.xfiles.design.EzTextButton
import com.xfiles.design.EzShapes
import com.xfiles.design.EzIcons
import com.xfiles.design.EzColors
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.Canvas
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
                    PrimaryActionButton("Allow camera", EzIcons.Camera, { ask.launch(Manifest.permission.CAMERA) }, Modifier.fillMaxWidth())
                    androidx.compose.material3.TextButton(onClick = {
                        settings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                    }) { Text("Open app settings") }
                }
                failed -> {
                    Text("Could not scan. Check camera access and try again.")
                    PrimaryActionButton("Try again", EzIcons.Refresh, { failed = false }, Modifier.fillMaxWidth())
                }
                code != null -> {
                    Column(
                        Modifier.weight(1f, fill = false).fillMaxWidth().glassCard(EzShapes.Large).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("Scanned content", style = MaterialTheme.typography.titleMedium)
                        SelectionContainer(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) { Text(code) }
                    }
                    PrimaryActionButton("Copy", EzIcons.SaveCopy, {
                        context.getSystemService(ClipboardManager::class.java)?.let {
                            it.setPrimaryClip(ClipData.newPlainText("Code", code))
                            Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                        }
                    }, Modifier.fillMaxWidth())
                    EzTextButton("Scan again", { result = null }, Modifier.fillMaxWidth())
                }
                else -> {
                    Text("Center one code in the camera view. Links won’t open automatically.")
                    val preview = remember(context) { PreviewView(context) }
                    Box(Modifier.fillMaxWidth().weight(1f).clip(EzShapes.Large), contentAlignment = Alignment.Center) {
                        AndroidView({ preview }, Modifier.fillMaxSize())
                        ScanFrame()
                    }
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

/** Four rounded corners that show where to hold the code. */
@Composable
private fun ScanFrame() {
    Canvas(Modifier.size(220.dp)) {
        val arm = 44.dp.toPx()
        val bend = 20.dp.toPx()
        val corner = Path().apply {
            moveTo(0f, arm)
            lineTo(0f, bend)
            quadraticTo(0f, 0f, bend, 0f)
            lineTo(arm, 0f)
        }
        for (turn in 0..3) rotate(turn * 90f) {
            drawPath(corner, EzColors.PrimaryLight.copy(alpha = 0.45f), style = Stroke(10.dp.toPx(), cap = StrokeCap.Round))
            drawPath(corner, Color.White, style = Stroke(5.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}
