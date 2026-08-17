package com.codexremote.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.codexremote.app.databinding.ActivityScannerBinding
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors

/**
 * 自研扫码页：CameraX 相机预览 + zxing core 连续解码。
 * 分析器优先用 toBitmap() 解码；失败时回退到 Y 平面解码，兼容更多设备。
 */
class ScannerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityScannerBinding
    private var camera: Camera? = null
    private var torchOn = false
    private val analyzerExecutor = Executors.newSingleThreadExecutor()
    private val tone = ToneGenerator(AudioManager.STREAM_SYSTEM, 100)
    private val reader = MultiFormatReader()

    @Volatile
    private var decoding = false

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            startCamera()
        } else {
            Toast.makeText(this, "未授予相机权限，请在系统设置中允许“相机”后再扫码", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityScannerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        reader.setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))

        binding.btnClose.setOnClickListener { finish() }
        binding.btnTorch.setOnClickListener { toggleTorch() }
        binding.previewView.scaleType = PreviewView.ScaleType.FILL_CENTER

        val hasCam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (hasCam) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(binding.previewView.surfaceProvider)
                }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analyzerExecutor, ::analyzeImage)

                val selector = CameraSelector.DEFAULT_BACK_CAMERA
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, selector, preview, analysis)
                binding.btnTorch.visibility = if (camera?.cameraInfo?.hasFlashUnit() == true) View.VISIBLE else View.GONE
            } catch (e: Exception) {
                Toast.makeText(this, "相机启动失败: ${e.message}", Toast.LENGTH_LONG).show()
                finish()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyzeImage(image: ImageProxy) {
        try {
            if (decoding) { image.close(); return }
            decoding = true
            Log.d(TAG, "frame ${image.width}x${image.height} rot=${image.imageInfo.rotationDegrees} fmt=${image.format}")
            val result = tryDecodeBitmap(image) ?: tryDecodeYuv(image)
            if (result != null) {
                Log.d(TAG, "DECODED: $result")
                runOnUiThread { onScanned(result) }
            } else {
                Log.d(TAG, "no code in frame")
            }
        } catch (e: Exception) {
            Log.w(TAG, "analyze err: ${e.message}")
        } finally {
            decoding = false
            image.close()
        }
    }

    private fun tryDecodeBitmap(image: ImageProxy): String? {
        return try {
            val bmp = image.toBitmap()
            val rotation = image.imageInfo.rotationDegrees
            val rotated = if (rotation != 0) {
                val m = Matrix()
                m.postRotate(rotation.toFloat())
                Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            } else bmp
            Log.d(TAG, "bitmap ok ${rotated.width}x${rotated.height}")
            val w = rotated.width
            val h = rotated.height
            val pixels = IntArray(w * h)
            rotated.getPixels(pixels, 0, w, 0, 0, w, h)
            val source = RGBLuminanceSource(w, h, pixels)
            decodeBinary(BinaryBitmap(HybridBinarizer(source)))
        } catch (e: Exception) {
            Log.w(TAG, "bitmap decode failed: ${e.message}")
            null
        }
    }

    private fun tryDecodeYuv(image: ImageProxy): String? {
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val data = ByteArray(buffer.remaining())
            buffer.get(data)
            val rotation = image.imageInfo.rotationDegrees
            var w = image.width
            var h = image.height
            var lum = data
            if (rotation == 90 || rotation == 270) {
                lum = rotateYuv90(data, w, h)
                val t = w; w = h; h = t
            }
            val source = PlanarYUVLuminanceSource(lum, w, h, 0, 0, w, h, false)
            decodeBinary(BinaryBitmap(HybridBinarizer(source)))
        } catch (e: Exception) {
            Log.w(TAG, "yuv decode failed: ${e.message}")
            null
        }
    }

    private fun decodeBinary(binary: BinaryBitmap): String? {
        return try {
            val r = reader.decodeWithState(binary)
            reader.reset()
            r.text
        } catch (e: Exception) {
            reader.reset()
            null
        }
    }

    private fun rotateYuv90(data: ByteArray, width: Int, height: Int): ByteArray {
        val out = ByteArray(data.size)
        val wh = width * height
        for (y in 0 until height) {
            for (x in 0 until width) {
                out[x * height + (height - 1 - y)] = data[y * width + x]
            }
        }
        // U/V 平面不用于亮度解码，只复制亮度部分；这里保持大小一致即可
        return out
    }

    private fun onScanned(content: String) {
        try { tone.startTone(ToneGenerator.TONE_PROP_BEEP, 150) } catch (e: Exception) { }
        try {
            val v = getSystemService(VIBRATOR_SERVICE) as Vibrator
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE))
            else @Suppress("DEPRECATION") v.vibrate(120)
        } catch (e: Exception) { }
        setResult(RESULT_OK, Intent().putExtra("qr_content", content))
        finish()
    }

    private fun toggleTorch() {
        val cam = camera ?: return
        torchOn = !torchOn
        cam.cameraControl.enableTorch(torchOn)
    }

    override fun onDestroy() {
        super.onDestroy()
        try { analyzerExecutor.shutdown() } catch (e: Exception) { }
        try { tone.release() } catch (e: Exception) { }
    }

    companion object {
        private const val TAG = "CodexScan"
    }
}