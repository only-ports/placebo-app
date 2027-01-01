package io.github.onlyports.placebo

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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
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
import io.github.onlyports.placebo.ui.Button
import io.github.onlyports.placebo.ui.Kind
import io.github.onlyports.placebo.ui.Notice
import io.github.onlyports.placebo.ui.Page
import io.github.onlyports.placebo.ui.Said
import io.github.onlyports.placebo.ui.Unfold
import io.github.onlyports.placebo.ui.edge
import io.github.onlyports.placebo.ui.res.*
import io.github.onlyports.placebo.ui.say
import io.github.onlyports.placebo.ui.widest
import java.util.concurrent.Executors
import org.jetbrains.compose.resources.stringResource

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
    Finder(isAllowed, isAsked, problem, { permission.launch(Manifest.permission.CAMERA) }, onBack) { Camera(onText) }
}

@Composable
fun Finder(isAllowed: Boolean, isAsked: Boolean, problem: Problem?, onAsk: () -> Unit, onBack: () -> Unit, camera: @Composable () -> Unit) {
    Page(stringResource(Res.string.scan), onBack, isScrolling = false) {
        if (isAllowed) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                camera()
                Canvas(Modifier.align(Alignment.Center).padding(32.dp).sizeIn(maxWidth = 280.dp, maxHeight = 280.dp).aspectRatio(1f)) { corners() }
                Box(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().widthIn(max = widest).padding(edge)) {
                    Unfold(problem) { Notice(say(it), isDanger = true) }
                }
            }
        } else if (isAsked) {
            Column(Modifier.widthIn(max = widest).verticalScroll(rememberScrollState()).padding(edge), Arrangement.spacedBy(16.dp)) {
                Notice(Said(stringResource(Res.string.camera_denied), stringResource(Res.string.camera_denied_more)))
                Button(stringResource(Res.string.camera_ask), onAsk, Modifier.fillMaxWidth(), Kind.Main)
            }
        }
    }
}

/** Where the code should be. */
private fun DrawScope.corners() {
    val (long, r) = 34.dp.toPx() to 10.dp.toPx()
    val one = Path().apply {
        moveTo(0f, long)
        lineTo(0f, r)
        quadraticTo(0f, 0f, r, 0f)
        lineTo(long, 0f)
    }
    for (i in 0..3) rotate(90f * i) { drawPath(one, Color.White, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round)) }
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
