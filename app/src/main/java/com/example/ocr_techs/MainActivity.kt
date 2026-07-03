package com.example.ocr_techs

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import okhttp3.OkHttpClient
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    // ML Kitの初期化：バーコードと日本語OCR
    private val barcodeScanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS).build()
    )
    private val recognizer = TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())

    private lateinit var previewView: PreviewView
    private lateinit var tvSeiban: TextView
    private lateinit var tvSeq: TextView
    private lateinit var tvBarcode: TextView
    private lateinit var tvKanriNo: TextView
    private lateinit var cameraExecutor: ExecutorService

    // スレッド間での状態管理用フラグ
    @Volatile private var isProcessing = false
    private var confirmedSeiban: String? = null
    private var confirmedSeq: String? = null
    private var confirmedBarcode: String? = null

    // OkHttp通信クライアント（タイムアウト5秒に設定）
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .build()

    @Volatile private var isApiCalling = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // UIパーツの紐付け
        previewView = findViewById(R.id.previewView)
        tvSeiban = findViewById(R.id.tvSeiban)
        tvSeq = findViewById(R.id.tvSeq)
        tvBarcode = findViewById(R.id.tvBarcode)
        tvKanriNo = findViewById(R.id.tvKanriNo)

        // クリアボタンのイベント設定
        val btnClear = findViewById<Button>(R.id.btnClear)
        btnClear.setOnClickListener { clearResults() }

        // カメラ解析用のスレッドプール
        cameraExecutor = Executors.newSingleThreadExecutor()

        // カメラ権限チェックと起動
        if (allPermissionsGranted()) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 10)
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }

            // 解析解像度の設定（フルHDベース）
            val resolutionSelector = androidx.camera.core.resolutionselector.ResolutionSelector.Builder()
                .setResolutionStrategy(
                    androidx.camera.core.resolutionselector.ResolutionStrategy(
                        android.util.Size(1080, 1920),
                        androidx.camera.core.resolutionselector.ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                    )
                )
                .build()

            val imageAnalysis = ImageAnalysis.Builder()
                .setResolutionSelector(resolutionSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()

            // カメラフレームごとの解析実行
            imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
                if (isProcessing) {
                    imageProxy.close()
                    return@setAnalyzer
                }
                processImageProxy(imageProxy)
            }
            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageAnalysis)
        }, ContextCompat.getMainExecutor(this))
    }

    // カメラの各フレームを画像解析するメソッド
    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    private fun processImageProxy(imageProxy: ImageProxy) {
        val mediaImage = imageProxy.image ?: run { imageProxy.close(); return }
        val image = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
        isProcessing = true

        // 解析終了後のリソース解放関数
        fun finishAnalysis() {
            imageProxy.close()
            isProcessing = false
        }

        // まずバーコードを読み取り、完了後にOCRへつなぐ（連鎖処理）
        barcodeScanner.process(image)
            .addOnSuccessListener { barcodes ->
                for (barcode in barcodes) {
                    val raw = barcode.rawValue
                    if (!raw.isNullOrBlank()) {
                        confirmedBarcode = raw
                        runOnUiThread { tvBarcode.text = "バーコード: $confirmedBarcode" }
                        break
                    }
                }
            }
            .addOnCompleteListener {
                executeOcr(image, ::finishAnalysis)
            }
    }

    // OCR（文字認識）実行メソッド
    private fun executeOcr(image: InputImage, onComplete: () -> Unit) {
        recognizer.process(image)
            .addOnSuccessListener { visionText ->
                val text = visionText.text
                Log.d("OCR_DEBUG", "認識テキスト: $text") // デバッグ用に読み取った文字をログ出力

                // 正規表現で製番とSEQを抽出
                val seibanMatch = Regex("[A-Za-z]{4}\\d{4}[A-Za-z]{3}\\d{2}").find(text.replace(" ", ""))?.value
                val allNumbers = Regex("\\b\\d{5}\\b").findAll(text)
                val foundSeq = allNumbers.firstOrNull()?.value

                // 製番が見つかったらAPI呼び出し
                if (seibanMatch != null && confirmedSeiban != seibanMatch) {
                    confirmedSeiban = seibanMatch
                    runOnUiThread { tvSeiban.text = "製番: $confirmedSeiban (照合中...)" }
                    fetchTechsData(seibanMatch)
                }
                // SEQが見つかったらUIに表示
                if (confirmedSeq == null && foundSeq != null && foundSeq != confirmedBarcode) {
                    confirmedSeq = foundSeq
                    runOnUiThread { tvSeq.text = "SEQ: $confirmedSeq" }
                }
            }
            .addOnCompleteListener { onComplete() }
    }

    // APIへデータを問い合わせるメソッド
    private fun fetchTechsData(seiban: String) {
        if (isApiCalling) return
        isApiCalling = true
        Log.d("DEBUG_API", "APIリクエスト送信: $seiban")

        val url = "http://192.168.3.6:8080/api/products/by-seiban/$seiban"
        val request = okhttp3.Request.Builder().url(url).build()

        client.newCall(request).enqueue(object : okhttp3.Callback {
            // 通信失敗時の処理
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                isApiCalling = false
                Log.e("DEBUG_API", "通信エラー: ${e.message}")
                runOnUiThread { tvSeiban.text = "製番: $seiban (接続エラー)" }
            }

            // 成功時のレスポンス処理
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                isApiCalling = false
                if (response.isSuccessful) {
                    val responseBody = response.body?.string() ?: ""
                    val obj = org.json.JSONObject(responseBody)
                    val kanriNo = obj.optString("seihin_kanri_no", "取得失敗")
                    runOnUiThread {
                        tvSeiban.text = "製番: $seiban (照合OK)"
                        tvKanriNo.text = "製品No: $kanriNo"
                    }
                } else {
                    runOnUiThread { tvSeiban.text = "製番: $seiban (応答なし: ${response.code})" }
                }
            }
        })
    }

    // 各結果をリセットするメソッド
    private fun clearResults() {
        runOnUiThread {
            confirmedSeiban = null
            confirmedSeq = null
            confirmedBarcode = null
            tvSeiban.text = "製番: 未検出"
            tvSeq.text = "SEQ: 未検出"
            tvBarcode.text = "バーコード: 未検出"
            tvKanriNo.text = "製品No: 未検出"
        }
    }

    private fun allPermissionsGranted() = arrayOf(Manifest.permission.CAMERA).all {
        ContextCompat.checkSelfPermission(baseContext, it) == PackageManager.PERMISSION_GRANTED
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown() // スレッド終了
    }
}