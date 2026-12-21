package com.zdownloader.app

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private enum class VideoQuality { BEST, Q720, Q480 }

    private lateinit var etUrl: EditText
    private lateinit var btnPaste: Button
    private lateinit var btnClear: Button
    private lateinit var rgFormat: RadioGroup
    private lateinit var rbVideo: RadioButton
    private lateinit var rbAudio: RadioButton
    private lateinit var rgQuality: RadioGroup
    private lateinit var rbBest: RadioButton
    private lateinit var rb720: RadioButton
    private lateinit var rb480: RadioButton
    private lateinit var btnDownload: Button
    private lateinit var btnCancel: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var tvStatus: TextView
    private lateinit var layoutActions: LinearLayout
    private lateinit var btnOpenFile: Button
    private lateinit var btnShareFile: Button
    private lateinit var btnUpdate: Button
    private lateinit var tvEngineVersion: TextView

    private val app: ZDownloaderApp
        get() = application as ZDownloaderApp

    @Volatile
    private var activeProcessId: String? = null

    @Volatile
    private var isDownloading = false

    private var activeDownloadJob: Job? = null
    private var lastSavedMedia: SavedMedia? = null

    private var pendingUrl: String? = null
    private var pendingAudioOnly: Boolean = false
    private var pendingQuality: VideoQuality = VideoQuality.BEST

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val url = pendingUrl
        pendingUrl = null
        if (granted && url != null) {
            beginDownload(url, pendingAudioOnly, pendingQuality)
        } else if (!granted) {
            tvStatus.text = "يجب منح صلاحية التخزين لحفظ الفيديو على هذا الإصدار من أندرويد"
            Toast.makeText(this, "صلاحية التخزين مطلوبة للحفظ", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupListeners()
        handleShareIntent(intent)
        prepareEngine()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun bindViews() {
        etUrl = findViewById(R.id.etUrl)
        btnPaste = findViewById(R.id.btnPaste)
        btnClear = findViewById(R.id.btnClear)
        rgFormat = findViewById(R.id.rgFormat)
        rbVideo = findViewById(R.id.rbVideo)
        rbAudio = findViewById(R.id.rbAudio)
        rgQuality = findViewById(R.id.rgQuality)
        rbBest = findViewById(R.id.rbBest)
        rb720 = findViewById(R.id.rb720)
        rb480 = findViewById(R.id.rb480)
        btnDownload = findViewById(R.id.btnDownload)
        btnCancel = findViewById(R.id.btnCancel)
        progressBar = findViewById(R.id.progressBar)
        tvStatus = findViewById(R.id.tvStatus)
        layoutActions = findViewById(R.id.layoutActions)
        btnOpenFile = findViewById(R.id.btnOpenFile)
        btnShareFile = findViewById(R.id.btnShareFile)
        btnUpdate = findViewById(R.id.btnUpdate)
        tvEngineVersion = findViewById(R.id.tvEngineVersion)
    }

    private fun setupListeners() {
        rgFormat.setOnCheckedChangeListener { _, checkedId ->
            val audioSelected = checkedId == R.id.rbAudio
            setQualitySelectorEnabled(!audioSelected)
        }

        btnPaste.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clipText = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
            if (clipText.isNullOrEmpty()) {
                Toast.makeText(this, "الحافظة فارغة", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val extracted = extractUrl(clipText) ?: clipText
            etUrl.setText(extracted)
            etUrl.setSelection(extracted.length)
        }

        btnClear.setOnClickListener {
            etUrl.text.clear()
            layoutActions.visibility = View.GONE
            lastSavedMedia = null
        }

        btnDownload.setOnClickListener {
            if (isDownloading) return@setOnClickListener
            val rawInput = etUrl.text.toString().trim()
            val url = extractUrl(rawInput)
            if (url.isNullOrEmpty()) {
                Toast.makeText(this, "من فضلك الصق رابط فيديو صحيح أولاً", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            etUrl.setText(url)
            val audioOnly = rbAudio.isChecked
            val quality = selectedQuality()
            checkStorageAndDownload(url, audioOnly, quality)
        }

        btnCancel.setOnClickListener {
            val pid = activeProcessId
            if (pid != null) {
                btnCancel.isEnabled = false
                tvStatus.text = "جاري إلغاء التحميل..."
                app.appScope.launch {
                    YoutubeDL.getInstance().destroyProcessById(pid)
                }
            }
        }

        btnOpenFile.setOnClickListener {
            val media = lastSavedMedia ?: return@setOnClickListener
            val openIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(media.uri, media.mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                startActivity(Intent.createChooser(openIntent, "فتح الملف"))
            } catch (_: Throwable) {
                Toast.makeText(this, "لا يوجد تطبيق لفتح هذا النوع من الملفات", Toast.LENGTH_SHORT).show()
            }
        }

        btnShareFile.setOnClickListener {
            val media = lastSavedMedia ?: return@setOnClickListener
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = media.mimeType
                putExtra(Intent.EXTRA_STREAM, media.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                startActivity(Intent.createChooser(shareIntent, "مشاركة الملف"))
            } catch (_: Throwable) {
                Toast.makeText(this, "تعذر مشاركة الملف", Toast.LENGTH_SHORT).show()
            }
        }

        btnUpdate.setOnClickListener {
            updateEngineManually()
        }

        findViewById<Button>(R.id.btnDevCall).setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:01092994559")))
            } catch (_: Throwable) {
                Toast.makeText(this, "تعذر فتح تطبيق الاتصال", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnDevWhatsapp).setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://wa.me/201092994559")))
            } catch (_: Throwable) {
                Toast.makeText(this, "تعذر فتح واتساب", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setQualitySelectorEnabled(enabled: Boolean) {
        rgQuality.alpha = if (enabled) 1.0f else 0.45f
        rbBest.isEnabled = enabled
        rb720.isEnabled = enabled
        rb480.isEnabled = enabled
    }

    private fun selectedQuality(): VideoQuality {
        return when {
            rb720.isChecked -> VideoQuality.Q720
            rb480.isChecked -> VideoQuality.Q480
            else -> VideoQuality.BEST
        }
    }

    private fun prepareEngine() {
        btnDownload.isEnabled = false
        btnUpdate.isEnabled = false
        tvStatus.text = "جاري تهيئة محرك التحميل..."

        lifecycleScope.launch {
            val initResult = app.awaitEngineReady()
            if (initResult.isFailure) {
                val err = initResult.exceptionOrNull()
                tvStatus.text = "خطأ في التهيئة: ${err?.localizedMessage ?: err?.javaClass?.simpleName}"
                btnDownload.isEnabled = true
                btnUpdate.isEnabled = true
                return@launch
            }

            refreshEngineVersionLabel()
            btnDownload.isEnabled = true
            btnUpdate.isEnabled = true
            tvStatus.text = "المحرك جاهز للعمل"

            val updated = withContext(Dispatchers.IO) {
                app.autoUpdateYtDlpIfNeeded { statusMsg ->
                    runOnUiThread {
                        if (!isDownloading) tvStatus.text = statusMsg
                    }
                }
            }
            if (updated && !isDownloading) {
                refreshEngineVersionLabel()
                tvStatus.text = "المحرك جاهز ومحدّث"
            }
        }
    }

    private fun refreshEngineVersionLabel() {
        val ver = try {
            YoutubeDL.getInstance().version(applicationContext)
        } catch (_: Throwable) {
            null
        }
        tvEngineVersion.text = if (!ver.isNullOrBlank()) {
            "نسخة yt-dlp: $ver"
        } else {
            "محرك yt-dlp + FFmpeg + QuickJS"
        }
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)
            if (!sharedText.isNullOrBlank()) {
                val extracted = extractUrl(sharedText) ?: sharedText.trim()
                etUrl.setText(extracted)
                etUrl.setSelection(extracted.length)
                Toast.makeText(this, "تم استلام الرابط جاهز للتحميل", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun extractUrl(text: String): String? {
        val match = URL_REGEX.find(text) ?: return null
        return match.value.trimEnd('.', ',', ';', ')', ']', '}')
    }

    private fun checkStorageAndDownload(
        url: String,
        audioOnly: Boolean,
        quality: VideoQuality
    ) {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            val hasPerm = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED

            if (!hasPerm) {
                pendingUrl = url
                pendingAudioOnly = audioOnly
                pendingQuality = quality
                storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                return
            }
        }
        beginDownload(url, audioOnly, quality)
    }

    private fun beginDownload(
        url: String,
        audioOnly: Boolean,
        quality: VideoQuality
    ) {
        isDownloading = true
        lastSavedMedia = null
        layoutActions.visibility = View.GONE
        btnDownload.isEnabled = false
        btnUpdate.isEnabled = false
        btnCancel.visibility = View.VISIBLE
        btnCancel.isEnabled = true
        progressBar.isIndeterminate = true
        progressBar.progress = 0
        tvStatus.text = "جاري تجهيز المحرك وتحليل الرابط..."

        val processId = "zdl_${UUID.randomUUID()}"
        activeProcessId = processId

        activeDownloadJob = app.appScope.launch {
            val tempDir = File(cacheDir, "dl_${System.currentTimeMillis()}").apply { mkdirs() }
            try {
                val ready = app.awaitEngineReady()
                if (ready.isFailure) {
                    throw ready.exceptionOrNull()
                        ?: IllegalStateException("فشل تهيئة المحرك")
                }

                val request = YoutubeDLRequest(url).apply {
                    addOption("-o", "${tempDir.absolutePath}/%(title).60B_%(id)s.%(ext)s")
                    addOption("--trim-filenames", "80")
                    addOption("--windows-filenames")
                    addOption("--no-mtime")
                    addOption("--no-playlist")
                    addOption("--retries", "3")
                    addOption("--fragment-retries", "3")
                    addOption("--socket-timeout", "30")

                    if (audioOnly) {
                        addOption("-x")
                        addOption("--audio-format", "mp3")
                        addOption("--audio-quality", "0")
                    } else {
                        addOption("-f", buildVideoFormatSelector(quality))
                        addOption("--merge-output-format", "mp4")
                    }
                }

                YoutubeDL.getInstance().execute(request, processId) { progress, etaInSeconds, line ->
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        if (progress < 0f) {
                            progressBar.isIndeterminate = true
                            val stageMsg = when {
                                line.contains("Merger", ignoreCase = true) ||
                                    line.contains("ffmpeg", ignoreCase = true) ||
                                    line.contains("ExtractAudio", ignoreCase = true) ->
                                    "جاري دمج ومعالجة الملف..."
                                else -> "جاري تحليل الرابط وجلب الصيغة..."
                            }
                            tvStatus.text = stageMsg
                        } else {
                            progressBar.isIndeterminate = false
                            val pct = progress.toInt().coerceIn(0, 100)
                            progressBar.progress = pct
                            tvStatus.text = if (etaInSeconds > 0L) {
                                "جاري التحميل: $pct% (المتبقي: ${etaInSeconds}ث)"
                            } else {
                                "جاري التحميل: $pct%"
                            }
                        }
                    }
                }

                withContext(Dispatchers.Main) {
                    if (!isDestroyed) {
                        progressBar.isIndeterminate = true
                        tvStatus.text = "جاري حفظ الملف في المعرض..."
                    }
                }

                val downloadedFile = findDownloadedFile(tempDir)
                    ?: throw IllegalStateException("لم يتم العثور على الملف بعد التحميل")

                val saved = MediaStoreHelper.saveMediaToPublicStorage(
                    context = applicationContext,
                    sourceFile = downloadedFile,
                    isAudio = audioOnly
                )

                withContext(Dispatchers.Main) {
                    lastSavedMedia = saved
                    progressBar.isIndeterminate = false
                    progressBar.progress = 100
                    tvStatus.text = "تم الحفظ بنجاح في:\n${saved.displayPath}"
                    layoutActions.visibility = View.VISIBLE
                    Toast.makeText(
                        this@MainActivity,
                        "تم التحميل والحفظ في المعرض",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } catch (_: YoutubeDL.CanceledException) {
                withContext(Dispatchers.Main) {
                    progressBar.isIndeterminate = false
                    progressBar.progress = 0
                    tvStatus.text = "تم إلغاء التحميل"
                }
            } catch (t: Throwable) {
                val friendlyError = formatFriendlyError(t)
                withContext(Dispatchers.Main) {
                    progressBar.isIndeterminate = false
                    progressBar.progress = 0
                    tvStatus.text = friendlyError
                }
            } finally {
                activeProcessId = null
                isDownloading = false
                tempDir.deleteRecursively()
                withContext(Dispatchers.Main) {
                    btnDownload.isEnabled = true
                    btnUpdate.isEnabled = true
                    btnCancel.visibility = View.GONE
                    btnCancel.isEnabled = true
                }
            }
        }
    }

    private fun buildVideoFormatSelector(quality: VideoQuality): String {
        return when (quality) {
            VideoQuality.BEST ->
                "bestvideo[vcodec^=avc1][ext=mp4]+bestaudio[ext=m4a]/bestvideo[ext=mp4]+bestaudio[ext=m4a]/best[ext=mp4]/best"
            VideoQuality.Q720 ->
                "bestvideo[height<=720][vcodec^=avc1][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=720][ext=mp4]+bestaudio[ext=m4a]/best[height<=720][ext=mp4]/best[height<=720]/best"
            VideoQuality.Q480 ->
                "bestvideo[height<=480][vcodec^=avc1][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=480][ext=mp4]+bestaudio[ext=m4a]/best[height<=480][ext=mp4]/best[height<=480]/best"
        }
    }

    private fun findDownloadedFile(dir: File): File? {
        val ignoredExtensions = setOf("part", "ytdl", "temp", "tmp")
        return dir.listFiles()
            ?.filter { file ->
                file.isFile &&
                    file.length() > 0L &&
                    file.extension.lowercase() !in ignoredExtensions
            }
            ?.maxByOrNull { it.length() }
    }

    private fun formatFriendlyError(t: Throwable): String {
        val raw = t.message?.trim().orEmpty()
        val errorLines = raw.lines()
            .filter { it.contains("ERROR:", ignoreCase = true) }
            .joinToString("\n")
            .ifBlank { raw.lines().takeLast(3).joinToString("\n") }
            .take(350)

        val hint = when {
            raw.contains("Private video", ignoreCase = true) ||
                raw.contains("login", ignoreCase = true) ||
                raw.contains("cookies", ignoreCase = true) ||
                raw.contains("Sign in", ignoreCase = true) ->
                "هذا الفيديو خاص أو يتطلب تسجيل دخول على المنصة."
            raw.contains("Unsupported URL", ignoreCase = true) ->
                "الرابط غير مدعوم أو غير مكتمل. تأكد من نسخ رابط الفيديو مباشرة."
            raw.contains("Unable to resolve", ignoreCase = true) ||
                raw.contains("Failed to resolve", ignoreCase = true) ||
                raw.contains("timed out", ignoreCase = true) ||
                raw.contains("Network is unreachable", ignoreCase = true) ->
                "تعذر الاتصال بالإنترنت أو الخادم. تحقق من الشبكة وحاول مرة أخرى."
            raw.contains("HTTP Error 403", ignoreCase = true) ||
                raw.contains("HTTP Error 429", ignoreCase = true) ||
                raw.contains("Unable to extract", ignoreCase = true) ->
                "المنصة رفضت الطلب أو غيّرت نظامها. اضغط \"تحديث محرك التحميل\" ثم أعد المحاولة."
            raw.contains("No space left", ignoreCase = true) ->
                "لا توجد مساحة تخزين كافية على الهاتف."
            else -> "فشل التحميل."
        }

        return if (errorLines.isNotBlank()) {
            "$hint\n\nالتفاصيل:\n$errorLines"
        } else {
            "$hint (${t.javaClass.simpleName})"
        }
    }

    private fun updateEngineManually() {
        btnUpdate.isEnabled = false
        btnDownload.isEnabled = false
        progressBar.isIndeterminate = true
        tvStatus.text = "جاري فحص وتحديث محرك التحميل..."

        lifecycleScope.launch {
            try {
                val ready = app.awaitEngineReady()
                if (ready.isFailure) {
                    throw ready.exceptionOrNull()
                        ?: IllegalStateException("فشل تهيئة المحرك")
                }

                val status = withContext(Dispatchers.IO) {
                    app.updateYtDlpNow()
                }
                refreshEngineVersionLabel()
                tvStatus.text = when (status) {
                    YoutubeDL.UpdateStatus.DONE -> "تم تحديث المحرك إلى أحدث إصدار بنجاح"
                    YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "المحرك محدّث بالفعل لأحدث إصدار"
                    null -> "انتهى فحص التحديث"
                }
            } catch (t: Throwable) {
                tvStatus.text = "فشل التحديث: ${t.localizedMessage ?: t.javaClass.simpleName}"
            } finally {
                progressBar.isIndeterminate = false
                if (!isDownloading) {
                    btnDownload.isEnabled = true
                }
                btnUpdate.isEnabled = true
            }
        }
    }

    companion object {
        private val URL_REGEX = Regex("""https?://[^\s<>"'()\[\]{}]+""")
    }
}
