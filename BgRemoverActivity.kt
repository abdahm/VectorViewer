package com.abd.xmlviewer

import android.graphics.Bitmap
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.activity.enableEdgeToEdge
import com.abd.xmlviewer.applyRootSystemBarsInsets

class BgRemoverActivity : AppCompatActivity() {

    private lateinit var previewView: ImageView
    private lateinit var tvTolerance: TextView
    private lateinit var seekTolerance: SeekBar
    private lateinit var btnPick: Button
    private lateinit var btnExport: Button

    private lateinit var engine: BackgroundRemoverEngine
    private lateinit var viewModel: BgRemoverViewModel

    private var pendingExportBitmap: Bitmap? = null
    private var currentZoom = 1f

    private val pickImageLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            uri?.let {
                val tolerance = seekTolerance.progress.coerceAtLeast(1)
                viewModel.processUri(it, tolerance = tolerance)
            }
        }

    private val createWebpLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("image/webp")) { uri: Uri? ->
            val bitmap = pendingExportBitmap
            pendingExportBitmap = null
            if (uri == null || bitmap == null || bitmap.isRecycled) return@registerForActivityResult

            btnExport.isEnabled = false
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    writeBitmapToUri(uri, bitmap)
                }
                btnExport.isEnabled = true
                Toast.makeText(
                    this@BgRemoverActivity,
                    if (ok) "WEBP সেভ হয়েছে" else "WEBP সেভ করা যায়নি",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_bg_remover)
        applyRootSystemBarsInsets(includeIme = true)
        
        findViewById<ImageButton>(R.id.btnHome).setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java)) }
        
        previewView = findViewById(R.id.previewView)
        tvTolerance = findViewById(R.id.tvTolerance)
        seekTolerance = findViewById(R.id.seekTolerance)
        btnPick = findViewById(R.id.btnPick)
        btnExport = findViewById(R.id.btnExport)

        // ডার্ক / লাইট চেকারবোর্ড
        val checkerboardContainer = findViewById<FrameLayout>(R.id.checkBc)
        val btnToggleCheckerboard = findViewById<ImageButton>(R.id.btnBgToggle)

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

        // জুম ও ক্লিয়ার বার
        val btnZoomIn = findViewById<ImageButton>(R.id.btnZoomIn)
        val btnZoomOut = findViewById<ImageButton>(R.id.btnZoomOut)
        val btnZoomReset = findViewById<ImageButton>(R.id.btnZoomReset)
        val btnClear = findViewById<Button>(R.id.btnClear)

        val minZoom = 0.5f
        val maxZoom = 4f
        val zoomStep = 0.25f

        fun applyZoom(zoom: Float) {
            currentZoom = zoom.coerceIn(minZoom, maxZoom)
            previewView.animate()
                .scaleX(currentZoom)
                .scaleY(currentZoom)
                .setDuration(120)
                .start()
        }

        btnZoomIn.setOnClickListener {
            applyZoom(currentZoom + zoomStep)
        }

        btnZoomOut.setOnClickListener {
            applyZoom(currentZoom - zoomStep)
        }

        btnZoomReset.setOnClickListener {
            previewView.translationX = 0f
            previewView.translationY = 0f
            applyZoom(1f)
        }

        btnClear.setOnClickListener {
            pendingExportBitmap = null
            currentZoom = 1f
            viewModel.clearCutout()
        }

        // ইঞ্জিন ও ভিউমডেল
        engine = BackgroundRemoverEngine(applicationContext)
        try {
            engine.initSegmenter()
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Model missing: ${e.message}",
                Toast.LENGTH_LONG
            ).show()
        }

        viewModel = BgRemoverViewModel(applicationContext, engine)

        setupToleranceSlider()

        btnPick.setOnClickListener {
            pickImageLauncher.launch("image/*")
        }

        btnExport.setOnClickListener {
            val bitmap = viewModel.cutout.value
            if (bitmap == null || bitmap.isRecycled) {
                Toast.makeText(this, "আগে একটি ছবি সিলেক্ট করুন", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            pendingExportBitmap = bitmap
            createWebpLauncher.launch("cutout_${System.currentTimeMillis()}.webp")
        }

        observeCutout()
    }

    private fun setupToleranceSlider() {
        val initial = viewModel.tolerance.value
        seekTolerance.progress = initial
        tvTolerance.text = "Tolerance: $initial"

        seekTolerance.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val value = progress.coerceAtLeast(1)
                tvTolerance.text = "Tolerance: $value"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val value = (seekBar?.progress ?: 36).coerceAtLeast(1)
                viewModel.updateTolerance(value)
            }
        })
    }

    private fun observeCutout() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.cutout.collect { bitmap ->
                    previewView.setImageBitmap(bitmap)
                    if (bitmap == null) {
                        currentZoom = 1f
                        previewView.animate().cancel()
                        previewView.scaleX = 1f
                        previewView.scaleY = 1f
                        previewView.translationX = 0f
                        previewView.translationY = 0f
                    }
                }
            }
        }
    }

    private fun writeBitmapToUri(uri: Uri, bitmap: Bitmap): Boolean {
        return try {
            contentResolver.openOutputStream(uri)?.use { out ->
                val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSLESS
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                val compressed = bitmap.compress(format, 100, out)
                out.flush()
                compressed
            } ?: false
        } catch (_: Exception) {
            false
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            pendingExportBitmap = null
            viewModel.releaseResources()
        }
        super.onDestroy()
    }
}
