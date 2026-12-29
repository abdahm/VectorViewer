package com.abd.xmlviewer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.abd.xmlviewer.nativebridge.VTracerNative
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

class SvgViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_IMAGE_URI = "extra_image_uri"
    }

    private lateinit var ivSourcePreview: ImageView
    private lateinit var tvSourceInfo: TextView
    private lateinit var tvSvgSize: TextView
    private lateinit var pbTracing: ProgressBar
    private lateinit var svgPreviewView: VectorPreviewView
    private lateinit var spTracerMode: Spinner
    private lateinit var sbColorPrecision: SeekBar
    private lateinit var tvPrecisionLabel: TextView

    private var selectedImageBytes: ByteArray? = null
    private var selectedFileName: String = "traced_vector.svg"
    private var lastGeneratedSvg: String? = null
    private var previewBitmap: Bitmap? = null

    private val tracerExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var isActivityDestroyed = false

    private val imagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let { loadImageFromUri(it, defaultBaseName = "image", showSuccessToast = true) }
    }

    private val saveSvgLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("image/svg+xml")
    ) { uri: Uri? ->
        val svgText = lastGeneratedSvg
        if (uri == null || svgText.isNullOrBlank()) return@registerForActivityResult
        try {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(svgText.toByteArray(Charsets.UTF_8))
            }
            Toast.makeText(this, "SVG ফাইল সেভ হয়েছে", Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
            Toast.makeText(this, "সেভ করতে সমস্যা হয়েছে", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openInputStreamForUri(uri: Uri) = when (uri.scheme) {
        "file" -> uri.path?.let { File(it).inputStream() }
        else -> contentResolver.openInputStream(uri)
    }

    private fun loadImageFromUri(
        uri: Uri,
        defaultBaseName: String = "image",
        showSuccessToast: Boolean = false
    ) {
        try {
            val bytes = openInputStreamForUri(uri)?.use { input -> input.readBytes() }
            if (bytes == null || bytes.isEmpty()) {
                Toast.makeText(this, "ছবি পড়া যায়নি", Toast.LENGTH_SHORT).show()
                return
            }

            val displayName = if (uri.scheme == "content") {
                queryDisplayName(uri)
            } else {
                null
            } ?: uri.lastPathSegment
                ?.substringAfterLast('/')
                ?.substringAfterLast(':')
                ?.takeIf { name -> name.isNotBlank() }
                ?: defaultBaseName

            val baseName = displayName.substringBeforeLast('.').ifBlank { "traced_vector" }
            selectedFileName = "$baseName.svg"
            selectedImageBytes = bytes

            setSourcePreview(bytes, displayName)
            if (showSuccessToast) {
                Toast.makeText(this, "ছবি সিলেক্ট হয়েছে", Toast.LENGTH_SHORT).show()
            }
        } catch (_: OutOfMemoryError) {
            Toast.makeText(this, "ছবিটি অনেক বড়", Toast.LENGTH_LONG).show()
        } catch (_: Throwable) {
            Toast.makeText(this, "ছবি পড়া যায়নি", Toast.LENGTH_SHORT).show()
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return cursor.getString(idx)
                }
            }
        return null
    }

    private fun formatSize(bytes: Int): String {
        val kb = bytes / 1024.0
        return if (kb >= 1024.0) {
            String.format(Locale.US, "%.2f MB", kb / 1024.0)
        } else {
            String.format(Locale.US, "%.1f KB", kb)
        }
    }

    private fun updateSvgSizeLabel(svg: String?) {
        if (svg.isNullOrBlank()) {
            tvSvgSize.text = "SVG সাইজ: —"
            return
        }
        val bytes = svg.toByteArray(Charsets.UTF_8).size
        tvSvgSize.text = "SVG সাইজ: ${formatSize(bytes)}"
    }

    private fun setSourcePreview(bytes: ByteArray, fileName: String) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)

        val maxSide = 1024
        var sample = 1
        while (bounds.outWidth / sample > maxSide || bounds.outHeight / sample > maxSide) {
            sample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)

        ivSourcePreview.setImageBitmap(decoded)
        previewBitmap?.let { old ->
            if (old !== decoded && !old.isRecycled) old.recycle()
        }
        previewBitmap = decoded

        tvSourceInfo.text = "$fileName • ${formatSize(bytes.size)}"
    }

    private fun clearSourcePreview() {
        selectedImageBytes = null
        ivSourcePreview.setImageDrawable(null)
        previewBitmap?.let { if (!it.isRecycled) it.recycle() }
        previewBitmap = null
        tvSourceInfo.text = "কোনো PNG/WebP সিলেক্ট করা হয়নি"
    }

    private fun normalizeColorPrecisionForTrace(rawPrecision: Int, mode: String): Int {
        if (mode == "bw") return rawPrecision.coerceIn(1, 10)
        return when (rawPrecision) {
            in Int.MIN_VALUE..2 -> 3
            in 3..8 -> rawPrecision
            else -> 8
        }
    }

    private fun startTracingProgress() {
        pbTracing.animate().cancel()
        pbTracing.alpha = 0.45f
        pbTracing.visibility = View.VISIBLE
        pbTracing.animate()
            .alpha(1f)
            .setDuration(600L)
            .withEndAction {
                if (!isActivityDestroyed && pbTracing.visibility == View.VISIBLE) {
                    pbTracing.animate()
                        .alpha(0.45f)
                        .setDuration(600L)
                        .withEndAction {
                            if (!isActivityDestroyed && pbTracing.visibility == View.VISIBLE) {
                                startTracingProgress()
                            }
                        }
                        .start()
                }
            }
            .start()
    }

    private fun stopTracingProgress() {
        pbTracing.animate().cancel()
        pbTracing.alpha = 1f
        pbTracing.visibility = View.GONE
    }

    private fun getClipboardText(): String? {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).coerceToText(this)?.toString()
    }
    private fun writeSvgToCache(svgText: String): Uri? {
    return try {
        val dir = File(cacheDir, "svg_handoff").apply { mkdirs() }
        val file = File(dir, "traced_latest.svg")
        file.writeText(svgText, Charsets.UTF_8)
        Uri.fromFile(file)
    } catch (_: Throwable) {
        null }
    }


    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_svg_viewer)
        applyRootSystemBarsInsets(includeIme = true)
        //
        val btnConvertToVector = findViewById<ImageButton>(R.id.btnConvertToVector)
        btnConvertToVector.setOnClickListener {
            val svgText = lastGeneratedSvg.orEmpty()
            if (svgText.isBlank()) {
                Toast.makeText(this, "আগে SVG তৈরি বা লোড করুন", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
        
            val intent = Intent(this, VectorDrawableActivity::class.java)
            val byteSize = svgText.toByteArray(Charsets.UTF_8).size
            val maxIntentBytes = 400 * 1024
        
            if (byteSize > maxIntentBytes) {
                val uri = writeSvgToCache(svgText)
                if (uri != null) {
                    intent.putExtra(VectorDrawableActivity.EXTRA_SVG_URI, uri.toString())
                } else {
                    Toast.makeText(this, "SVG ফাইল প্রস্তুত করা যায়নি", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
            } else {
                intent.putExtra(VectorDrawableActivity.EXTRA_SVG_CODE, svgText)
            }
        
            startActivity(intent)
        }
        
        //

        val checkerboardContainer = findViewById<FrameLayout>(R.id.checkerboardContainer)
        val btnToggleCheckerboard = findViewById<ImageButton>(R.id.btnToggleCheckerboard)

        val checkerboardDrawable = CheckerboardDrawable(
            context = this,
            cellSizeDp = 10f,
            isDarkMode = false
        )
        checkerboardContainer.background = checkerboardDrawable

        fun updateCheckerboardIcon(isDark: Boolean) {
            btnToggleCheckerboard.setImageResource(R.drawable.sun_moon)
            btnToggleCheckerboard.rotation = if (isDark) 0f else 180f
        }
        updateCheckerboardIcon(checkerboardDrawable.isDarkMode())

        btnToggleCheckerboard.setOnClickListener {
            val nextDarkMode = !checkerboardDrawable.isDarkMode()
            checkerboardDrawable.setDarkMode(nextDarkMode)
            updateCheckerboardIcon(nextDarkMode)
        }

        val btnSvgUpload = findViewById<Button>(R.id.btnSvgUpload)
        val btnSvgClear = findViewById<Button>(R.id.btnSvgClear)
        val btnSvgPaste = findViewById<Button>(R.id.btnSvgPaste)
        val btnSvgConvert = findViewById<Button>(R.id.btnSvgConvert)
        val btnSvgCopy = findViewById<Button>(R.id.btnSvgCopy)
        val btnSvgSave = findViewById<Button>(R.id.btnSvgSave)

        ivSourcePreview = findViewById(R.id.ivSourcePreview)
        tvSourceInfo = findViewById(R.id.tvSourceInfo)
        tvSvgSize = findViewById(R.id.tvSvgSize)
        pbTracing = findViewById(R.id.pbTracing)
        svgPreviewView = findViewById(R.id.svgPreviewView)
        spTracerMode = findViewById(R.id.spTracerMode)
        sbColorPrecision = findViewById(R.id.sbColorPrecision)
        tvPrecisionLabel = findViewById(R.id.tvPrecisionLabel)

        findViewById<ImageButton>(R.id.btnZoomIn).setOnClickListener { svgPreviewView.zoomIn() }
        findViewById<ImageButton>(R.id.btnZoomOut).setOnClickListener { svgPreviewView.zoomOut() }
        findViewById<ImageButton>(R.id.btnZoomReset).setOnClickListener { svgPreviewView.resetZoom() }

        findViewById<ImageButton>(R.id.btnHome).setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java))
        }

        btnSvgSave.text = "সেভ SVG"
        updateSvgSizeLabel(null)

        val modes = listOf("spline", "bw")
        spTracerMode.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, modes)
        spTracerMode.setSelection(0)

        sbColorPrecision.min = 1
        sbColorPrecision.progress = 6
        tvPrecisionLabel.text = "Precision: 6"
        sbColorPrecision.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val value = progress.coerceIn(1, 10)
                tvPrecisionLabel.text = "Precision: $value"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        intent?.getStringExtra("EXTRA_SVG_CODE")?.let { initialCode ->
            if (initialCode.isNotBlank()) {
                lastGeneratedSvg = initialCode
                updateSvgSizeLabel(initialCode)
                svgPreviewView.post {
                    if (!isActivityDestroyed) svgPreviewView.renderVectorXml(initialCode)
                }
            }
        }

        intent?.getStringExtra(EXTRA_IMAGE_URI)?.let { rawUri ->
            if (rawUri.isNotBlank()) {
                val uri = Uri.parse(rawUri)
                loadImageFromUri(
                    uri = uri,
                    defaultBaseName = "cutout_for_svg.png",
                    showSuccessToast = false
                )
            }
        }

        btnSvgUpload.setOnClickListener {
            imagePickerLauncher.launch(arrayOf("image/png", "image/webp"))
        }

        btnSvgClear.setOnClickListener {
            clearSourcePreview()
            lastGeneratedSvg = null
            updateSvgSizeLabel(null)
            svgPreviewView.renderVectorXml("")
        }

        btnSvgPaste.setOnClickListener {
            val pasted = getClipboardText()
            if (pasted.isNullOrBlank()) {
                Toast.makeText(this, "ক্লিপবোর্ডে কোনো SVG কোড নেই", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            lastGeneratedSvg = pasted
            updateSvgSizeLabel(pasted)
            svgPreviewView.renderVectorXml(pasted)
            Toast.makeText(this, "SVG কোড পেস্ট করা হয়েছে", Toast.LENGTH_SHORT).show()
        }

        btnSvgConvert.setOnClickListener {
            val bytes = selectedImageBytes
            if (bytes == null || bytes.isEmpty()) {
                Toast.makeText(this, "আগে একটি PNG বা WebP ছবি সিলেক্ট করুন", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val selectedMode = spTracerMode.selectedItem?.toString() ?: "spline"
            val rawPrecision = sbColorPrecision.progress.coerceIn(1, 10)
            val effectivePrecision = normalizeColorPrecisionForTrace(rawPrecision, selectedMode)

            btnSvgConvert.isEnabled = false
            btnSvgConvert.text = "Tracing..."
            startTracingProgress()

            tracerExecutor.execute {
                val svgResult = try {
                    VTracerNative.tracePngBytesToSvg(bytes, selectedMode, effectivePrecision).orEmpty()
                } catch (_: Throwable) {
                    ""
                }

                runOnUiThread {
                    if (isActivityDestroyed) return@runOnUiThread
                    stopTracingProgress()
                    btnSvgConvert.isEnabled = true
                    btnSvgConvert.text = "to SVG"

                    if (svgResult.isBlank()) {
                        Toast.makeText(this, "SVG তৈরি করা যায়নি", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    lastGeneratedSvg = svgResult
                    updateSvgSizeLabel(svgResult)
                    svgPreviewView.renderVectorXml(svgResult)
                    Toast.makeText(
                        this,
                        "SVG তৈরি হয়েছে ($selectedMode, p=$effectivePrecision)",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        btnSvgCopy.setOnClickListener {
            val text = lastGeneratedSvg.orEmpty()
            if (text.isBlank()) {
                Toast.makeText(this, "কপি করার মতো SVG কোড নেই", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val byteSize = text.toByteArray(Charsets.UTF_8).size
            val maxClipboardBytes = 900 * 1024

            if (byteSize > maxClipboardBytes) {
                Toast.makeText(
                    this,
                    "SVG সাইজ ${formatSize(byteSize)} — ক্লিপবোর্ডে নাও ধরতে পারে, 'সেভ SVG' খুলছি।",
                    Toast.LENGTH_LONG
                ).show()
                saveSvgLauncher.launch(selectedFileName)
                return@setOnClickListener
            }

            try {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("SVG", text))
                Toast.makeText(this, "SVG কপি হয়েছে (${formatSize(byteSize)})", Toast.LENGTH_SHORT).show()
            } catch (_: Throwable) {
                Toast.makeText(
                    this,
                    "কপি করা যায়নি (${formatSize(byteSize)}), 'সেভ SVG' খুলছি।",
                    Toast.LENGTH_LONG
                ).show()
                saveSvgLauncher.launch(selectedFileName)
            }
        }

        btnSvgSave.setOnClickListener {
            val text = lastGeneratedSvg.orEmpty()
            if (text.isBlank()) {
                Toast.makeText(this, "সেভ করার মতো SVG কোড নেই", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            saveSvgLauncher.launch(selectedFileName)
        }
    }

    override fun onDestroy() {
        isActivityDestroyed = true
        stopTracingProgress()
        selectedImageBytes = null
        lastGeneratedSvg = null
        ivSourcePreview.setImageDrawable(null)
        previewBitmap?.let { if (!it.isRecycled) it.recycle() }
        previewBitmap = null
        tracerExecutor.shutdownNow()
        super.onDestroy()
    }
}
