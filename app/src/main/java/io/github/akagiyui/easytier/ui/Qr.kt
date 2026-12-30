package io.github.akagiyui.easytier.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import io.github.akagiyui.easytier.*
import io.github.akagiyui.easytier.engine.*
import io.github.akagiyui.easytier.model.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*

/** QR payloads use the same TOML schema and validation as document imports. */
internal object MeshQr {
    fun encode(toml: String): Bitmap {
        require(toml.toByteArray().size <= 2200) { "配置较长，无法放入一张二维码。请改用 TOML 文件。" }
        val matrix =
            QRCodeWriter()
                .encode(
                    toml,
                    BarcodeFormat.QR_CODE,
                    880,
                    880,
                    mapOf(
                        EncodeHintType.CHARACTER_SET to "UTF-8",
                        EncodeHintType.MARGIN to 4,
                        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                    ),
                )
        val pixels =
            IntArray(matrix.width * matrix.height) { i ->
                if (matrix[i % matrix.width, i / matrix.width]) android.graphics.Color.BLACK
                else android.graphics.Color.WHITE
            }
        return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
    }

    fun decode(image: LuminanceSource): String? =
        try {
            QRCodeReader()
                .decode(
                    BinaryBitmap(HybridBinarizer(image)),
                    mapOf(
                        DecodeHintType.TRY_HARDER to true,
                        DecodeHintType.CHARACTER_SET to "UTF-8",
                    ),
                )
                .text
        } catch (_: ReaderException) {
            null
        }

    fun decode(bitmap: Bitmap): String? {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return decode(RGBLuminanceSource(bitmap.width, bitmap.height, pixels))
    }

    fun read(context: Context, uri: Uri): String {
        require(uri.scheme == "content") { "请选择二维码图片" }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val resolver = context.contentResolver
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        val size = maxOf(options.outHeight, options.outWidth)
        require(size in 1..32768) { "无法读取图片尺寸" }
        options.inJustDecodeBounds = false
        while (size / options.inSampleSize.coerceAtLeast(1) > 1920) options.inSampleSize =
            options.inSampleSize.coerceAtLeast(1) * 2
        val bitmap =
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                ?: throw IllegalArgumentException("无法读取图片")
        try {
            return decode(bitmap) ?: throw IllegalArgumentException("未能识别二维码，请提供清晰、完整的二维码")
        } finally {
            bitmap.recycle()
        }
    }
}

@Composable
internal fun ProtectWindow() {
    val window = androidx.activity.compose.LocalActivity.current?.window
    DisposableEffect(window) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val hadFlag = ((window?.attributes?.flags ?: 0) and flag) != 0
        if (!hadFlag) window?.addFlags(flag)
        onDispose { if (!hadFlag) window?.clearFlags(flag) }
    }
}

@Composable
internal fun ShareQr(p: Network, close: () -> Unit) {
    var error by remember { mutableStateOf("") }
    val image by
        produceState<Bitmap?>(null, p) {
            try {
                value = withContext(Dispatchers.Default) { MeshQr.encode(Native.format(p.config)) }
            } catch (e: Exception) {
                error = reason(e)
            }
        }
    AlertDialog(
        onDismissRequest = close,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (error.isNotEmpty()) Detail(error, tint = color.error)
                else {
                    image?.let {
                        Image(
                            it.asImageBitmap(),
                            "网络配置二维码",
                            Modifier.fillMaxWidth().aspectRatio(1f),
                            filterQuality = FilterQuality.None,
                        )
                    } ?: LinearProgressIndicator()
                    Detail("请用另一台设备的 EasyTier 扫码。二维码包含明文密钥，请勿向他人展示。")
                }
            }
        },
        confirmButton = { TextButton(close) { Text("完成") } },
    )
}

@Composable
internal fun ImportQr(vm: AppModel, close: () -> Unit) {
    val context = LocalContext.current
    var camera by remember { mutableStateOf(false) }
    val request =
        rememberLauncherForActivityResult(RequestPermission()) { allowed ->
            if (allowed) camera = true else vm.notice("未授权相机，仍可选择二维码图片")
        }
    val gallery =
        rememberLauncherForActivityResult(OpenDocument()) { uri ->
            if (uri != null) {
                close()
                vm.importConfig { MeshQr.read(context, uri) }
            }
        }
    val scan: () -> Unit = {
        if (
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
            camera = true
        else request.launch(Manifest.permission.CAMERA)
    }
    AlertDialog(
        onDismissRequest = close,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("扫码导入") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (camera)
                    CameraScan({
                        camera = false
                        vm.notice("相机不可用，请选择二维码图片")
                    }) { value ->
                        close()
                        vm.importConfig { value }
                    }
                Detail("支持包含 EasyTier TOML 的二维码。识别在本机完成，先预览配置，确认后再保存。")
                if (!camera) Action("打开相机", IconPath.QR, click = scan)
                TextButton(
                    onClick = {
                        camera = false
                        gallery.launch(arrayOf("image/*"))
                    },
                ) {
                    Text("从图片识别")
                }
            }
        },
        confirmButton = { TextButton(close) { Text("取消") } },
    )
}

@Composable
private fun CameraScan(failed: () -> Unit, result: (String) -> Unit) {
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val preview = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val onFailure by rememberUpdatedState(failed)
    val onResult by rememberUpdatedState(result)
    AndroidView(
        factory = { preview },
        modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(corners),
    )
    DisposableEffect(owner) {
        val executor = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(context)
        val done = AtomicBoolean()
        var controller: LifecycleCameraController? = null
        try {
            val cam = LifecycleCameraController(context)
            controller = cam
            cam.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
            cam.setImageAnalysisAnalyzer(executor) { frame ->
                try {
                    if (!done.get()) {
                        val y = frame.planes[0]
                        val bytes = ByteArray(y.buffer.remaining())
                        y.buffer.get(bytes)
                        val code =
                            MeshQr.decode(
                                PlanarYUVLuminanceSource(
                                    bytes,
                                    y.rowStride,
                                    frame.height,
                                    0,
                                    0,
                                    frame.width,
                                    frame.height,
                                    false,
                                ),
                            )
                        if (code != null)
                            main.execute { if (done.compareAndSet(false, true)) onResult(code) }
                    }
                } catch (_: Exception) {
                    main.execute { if (done.compareAndSet(false, true)) onFailure() }
                } finally {
                    frame.close()
                }
            }
            preview.controller = cam
            cam.bindToLifecycle(owner)
            val future = cam.initializationFuture
            future.addListener(
                {
                    if (runCatching { future.get() }.isFailure && done.compareAndSet(false, true))
                        onFailure()
                },
                main,
            )
        } catch (_: Exception) {
            main.execute { if (done.compareAndSet(false, true)) onFailure() }
        }
        onDispose {
            done.set(true)
            controller?.clearImageAnalysisAnalyzer()
            controller?.unbind()
            preview.controller = null
            executor.shutdown()
        }
    }
}
