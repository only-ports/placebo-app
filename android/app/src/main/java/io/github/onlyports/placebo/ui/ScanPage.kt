package io.github.onlyports.placebo.ui

import android.Manifest
import android.content.pm.PackageManager
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import io.github.onlyports.placebo.Problem
import io.github.onlyports.placebo.R
import io.github.onlyports.placebo.say
import java.util.concurrent.Executors

@Composable
fun ScanPage(problem: Problem?, onText: (String) -> Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    var isAllowed by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var isAsked by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        isAllowed = it
        isAsked = true
    }
    LaunchedEffect(Unit) { if (!isAllowed) permission.launch(Manifest.permission.CAMERA) }
    Page(stringResource(R.string.scan), onBack, isScrolling = false) {
        Column(Modifier.fillMaxSize().padding(edge), Arrangement.spacedBy(16.dp)) {
            when {
                isAllowed -> {
                    Text(stringResource(R.string.scan_about), color = colors.text2)
                    if (problem != null) Notice(context.say(problem))
                    val shape = RoundedCornerShape(6.dp)
                    Box(Modifier.fillMaxWidth().weight(1f).clip(shape).border(1.dp, colors.line, shape)) { Camera(onText) }
                }
                isAsked -> {
                    Notice(stringResource(R.string.camera_denied))
                    Button(stringResource(R.string.camera_ask), { permission.launch(Manifest.permission.CAMERA) })
                }
            }
        }
    }
}

@Composable
private fun Camera(onText: (String) -> Boolean) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val found by rememberUpdatedState(onText)
    val worker = remember { Executors.newSingleThreadExecutor() }
    val camera = remember {
        var last = ""
        LifecycleCameraController(context).apply {
            cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
            setEnabledUseCases(LifecycleCameraController.IMAGE_ANALYSIS)
            // The code of AmneziaWG is dense, a small picture is not enough for it.
            imageAnalysisResolutionSelector = ResolutionSelector.Builder()
                .setResolutionStrategy(ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()
            imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
            setImageAnalysisAnalyzer(worker) { image ->
                val text = image.use(::codeIn)
                if (text != null && text != last) { // the same code is not refused again and again
                    last = text
                    ContextCompat.getMainExecutor(context).execute { found(text) }
                }
            }
        }
    }
    DisposableEffect(owner) {
        camera.bindToLifecycle(owner)
        onDispose {
            camera.unbind()
            worker.shutdown()
        }
    }
    AndroidView({ PreviewView(it).apply { controller = camera } }, Modifier.fillMaxSize())
}

/** Reads a QR code from the brightness of a picture, which way it is turned does not matter. */
private fun codeIn(image: ImageProxy): String? {
    val plane = image.planes[0]
    val data = ByteArray(plane.buffer.remaining()).also { plane.buffer.get(it) }
    if (data.size < plane.rowStride * (image.height - 1) + image.width) return null
    val rows = data.copyOf(plane.rowStride * image.height)
    val source = PlanarYUVLuminanceSource(rows, plane.rowStride, image.height, 0, 0, image.width, image.height, false)
    return try {
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)), mapOf(DecodeHintType.TRY_HARDER to true)).text
    } catch (_: ReaderException) {
        null
    }
}
