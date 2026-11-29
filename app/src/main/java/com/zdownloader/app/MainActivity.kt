package com.zdownloader.app

import android.content.Intent
import android.media.MediaScannerConnection
import android.os.Bundle
import android.os.Environment
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var etUrl: EditText
    private lateinit var rbAudio: RadioButton
    private lateinit var btnDownload: Button
    private lateinit var btnUpdate: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var tvStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etUrl = findViewById(R.id.etUrl)
        rbAudio = findViewById(R.id.rbAudio)
        btnDownload = findViewById(R.id.btnDownload)
        btnUpdate = findViewById(R.id.btnUpdate)
        progressBar = findViewById(R.id.progressBar)
        tvStatus = findViewById(R.id.tvStatus)

        // تهيئة محرك yt-dlp و FFmpeg
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                YoutubeDL.getInstance().init(applicationContext)
                FFmpeg.getInstance().init(applicationContext)
                withContext(Dispatchers.Main) {
                    tvStatus.text = "المحرك جاهز للعمل"
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    tvStatus.text = "خطأ في التهيئة: ${e.localizedMessage}"
                }
            }
        }

        // استقبال الرابط لو جاي من Share
        handleShareIntent(intent)

        btnDownload.setOnClickListener {
            val url = etUrl.text.toString().trim()
            if (url.isEmpty()) {
                Toast.makeText(this, "من فضلك الصق الرابط أولاً", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startDownload(url, rbAudio.isChecked)
        }

        btnUpdate.setOnClickListener {
            updateEngine()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let { sharedText ->
                etUrl.setText(sharedText)
            }
        }
    }

    private fun startDownload(url: String, audioOnly: Boolean) {
        btnDownload.isEnabled = false
        progressBar.progress = 0
        tvStatus.text = "جاري تجهيز التحميل..."

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val downloadDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "ZDownloader"
                )
                if (!downloadDir.exists()) downloadDir.mkdirs()

                val request = YoutubeDLRequest(url)
                request.addOption("-o", "${downloadDir.absolutePath}/%(title)s.%(ext)s")
                request.addOption("--no-mtime")

                if (audioOnly) {
                    request.addOption("-x")
                    request.addOption("--audio-format", "mp3")
                } else {
                    request.addOption("-f", "bestvideo[ext=mp4]+bestaudio[ext=m4a]/best[ext=mp4]/best")
                    request.addOption("--merge-output-format", "mp4")
                }

                YoutubeDL.getInstance().execute(request) { progress, etaInSeconds, _ ->
                    runOnUiThread {
                        progressBar.progress = progress.toInt().coerceIn(0, 100)
                        tvStatus.text = "جاري التحميل: ${progress.toInt()}% (المتبقي: ${etaInSeconds}ث)"
                    }
                }

                // تحديث المعرض عشان الفيديو يظهر فوراً
                MediaScannerConnection.scanFile(
                    applicationContext,
                    arrayOf(downloadDir.absolutePath),
                    null,
                    null
                )

                withContext(Dispatchers.Main) {
                    progressBar.progress = 100
                    tvStatus.text = "تم التحميل بنجاح في Downloads/ZDownloader"
                    btnDownload.isEnabled = true
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    tvStatus.text = "فشل التحميل: ${e.localizedMessage}"
                    btnDownload.isEnabled = true
                }
            }
        }
    }

    private fun updateEngine() {
        btnUpdate.isEnabled = false
        tvStatus.text = "جاري تحديث المحرك..."
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val status = YoutubeDL.getInstance().updateYoutubeDL(applicationContext)
                withContext(Dispatchers.Main) {
                    tvStatus.text = "حالة التحديث: $status"
                    btnUpdate.isEnabled = true
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    tvStatus.text = "فشل التحديث: ${e.localizedMessage}"
                    btnUpdate.isEnabled = true
                }
            }
        }
    }
}
