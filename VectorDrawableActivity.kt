package com.abd.xmlviewer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.enableEdgeToEdge
import com.abd.xmlviewer.applyRootSystemBarsInsets
import java.io.File

class VectorDrawableActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SVG_CODE = "EXTRA_SVG_CODE"
        const val EXTRA_SVG_URI = "extra_svg_uri"
    }

    private lateinit var etXmlCode: EditText
    private lateinit var vectorPreviewView: VectorPreviewView
    private var isUpdatingProgrammatically = false
    private var previousSvgCode: String? = null
    private var activeLargeXmlContent: String? = null

    private var syncUndoButtonState: (() -> Unit)? = null

    private val maxEditorChars = 120_000

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            try {
                contentResolver.openInputStream(it)?.use { input ->
                    val content = input.bufferedReader().readText()
                    previousSvgCode = null
                    syncUndoButtonState?.invoke()
                    loadXmlIntoViewAndEditor(content)
                }
            } catch (_: OutOfMemoryError) {
                Toast.makeText(this, "ফাইলটি অনেক বড় (মেমোরি সীমা ছাড়িয়েছে)", Toast.LENGTH_LONG).show()
            } catch (_: Throwable) {
                Toast.makeText(this, "ফাইল পড়া যায়নি", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val saveXmlLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/xml")
    ) { uri: Uri? ->
        uri?.let {
            try {
                val contentToSave = activeLargeXmlContent ?: etXmlCode.text.toString()
                contentResolver.openOutputStream(it)?.use { out ->
                    out.write(contentToSave.toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(this, "XML ফাইল সেভ হয়েছে", Toast.LENGTH_SHORT).show()
            } catch (_: Throwable) {
                Toast.makeText(this, "সেভ করতে সমস্যা হয়েছে", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openInputStreamForUri(uri: Uri) = when (uri.scheme) {
        "file" -> uri.path?.let { File(it).inputStream() }
        else -> contentResolver.openInputStream(uri)
    }

    private fun handleIncomingSvgIntent(targetIntent: Intent?) {
        val initialCode = targetIntent?.getStringExtra(EXTRA_SVG_CODE)
        if (!initialCode.isNullOrBlank()) {
            previousSvgCode = null
            syncUndoButtonState?.invoke()
            loadXmlIntoViewAndEditor(initialCode)
            return
        }

        val rawUri = targetIntent?.getStringExtra(EXTRA_SVG_URI)
        if (!rawUri.isNullOrBlank()) {
            try {
                val uri = Uri.parse(rawUri)
                val content = openInputStreamForUri(uri)?.use { input ->
                    input.bufferedReader(Charsets.UTF_8).readText()
                }
                if (!content.isNullOrBlank()) {
                    previousSvgCode = null
                    syncUndoButtonState?.invoke()
                    loadXmlIntoViewAndEditor(content)
                }
            } catch (_: OutOfMemoryError) {
                Toast.makeText(this, "SVG ফাইলটি অনেক বড়", Toast.LENGTH_LONG).show()
            } catch (_: Throwable) {
                Toast.makeText(this, "SVG রিসিভ করা যায়নি", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun loadXmlIntoViewAndEditor(content: String) {
        if (content.length > maxEditorChars) {
            activeLargeXmlContent = content
            val kb = (content.length / 1024).coerceAtLeast(1)
            setEditorTextSafe("<!-- বড় ফাইল ($kb KB): প্রিভিউ লোড করা হয়েছে -->")
            Toast.makeText(this, "বড় ফাইল ($kb KB) প্রিভিউতে লোড হয়েছে", Toast.LENGTH_SHORT).show()
        } else {
            activeLargeXmlContent = null
            setEditorTextSafe(content)
        }
        vectorPreviewView.renderVectorXml(content)
    }

    private fun setEditorTextSafe(text: String) {
        isUpdatingProgrammatically = true
        etXmlCode.setText(text)
        etXmlCode.setSelection(0)
        etXmlCode.scrollTo(0, 0)
        isUpdatingProgrammatically = false
    }

    private fun getClipboardText(): String? {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).coerceToText(this)?.toString()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingSvgIntent(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_vector_drawable)
        applyRootSystemBarsInsets(includeIme = true)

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

        val btnUploadXml = findViewById<Button>(R.id.btnUploadXml)
        val btnClear = findViewById<Button>(R.id.btnClear)
        val btnPasteCode = findViewById<Button>(R.id.btnPasteCode)
        val btnConvertSvg = findViewById<Button>(R.id.btnConvertSvg)
        val btnUndoConvert = findViewById<ImageButton>(R.id.btnUndoConvert)
        val btnCopyCode = findViewById<Button>(R.id.btnCopyCode)
        val btnSaveXml = findViewById<Button>(R.id.btnSaveXml)
        val btnJumpTop = findViewById<Button>(R.id.btnJumpTop)
        val btnJumpBottom = findViewById<Button>(R.id.btnJumpBottom)

        findViewById<ImageButton>(R.id.btnHome).setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java))
        }

        etXmlCode = findViewById(R.id.etXmlCode)
        vectorPreviewView = findViewById(R.id.vectorPreviewView)

        val btnZoomIn = findViewById<ImageButton>(R.id.btnZoomIn)
        val btnZoomOut = findViewById<ImageButton>(R.id.btnZoomOut)
        val btnZoomReset = findViewById<ImageButton>(R.id.btnZoomReset)

        btnZoomIn.setOnClickListener { vectorPreviewView.zoomIn() }
        btnZoomOut.setOnClickListener { vectorPreviewView.zoomOut() }
        btnZoomReset.setOnClickListener { vectorPreviewView.resetZoom() }

        fun syncUndoState() {
            val hasUndo = !previousSvgCode.isNullOrEmpty()
            btnUndoConvert.isEnabled = hasUndo
            btnUndoConvert.alpha = if (hasUndo) 1.0f else 0.45f
        }
        syncUndoButtonState = ::syncUndoState
        syncUndoState()

        btnUploadXml.setOnClickListener {
            filePickerLauncher.launch(arrayOf("text/xml", "application/xml", "image/svg+xml", "*/*"))
        }

        btnClear.setOnClickListener {
            previousSvgCode = null
            activeLargeXmlContent = null
            syncUndoState()
            setEditorTextSafe("")
            vectorPreviewView.renderVectorXml("")
        }

        btnPasteCode.setOnClickListener {
            val pasted = getClipboardText()
            if (pasted.isNullOrBlank()) {
                Toast.makeText(this, "ক্লিপবোর্ডে কোনো কোড নেই", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            previousSvgCode = null
            syncUndoState()
            loadXmlIntoViewAndEditor(pasted)
            Toast.makeText(this, "কোড পেস্ট করা হয়েছে", Toast.LENGTH_SHORT).show()
        }

        btnConvertSvg.setOnClickListener {
            val raw = activeLargeXmlContent ?: etXmlCode.text?.toString().orEmpty()
            if (raw.isBlank()) {
                Toast.makeText(this, "কনভার্ট করার মতো কোড নেই", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            try {
                val convertedVector = SvgToVectorConverter.convert(raw)
                previousSvgCode = raw
                syncUndoState()
                loadXmlIntoViewAndEditor(convertedVector)
                Toast.makeText(this, "Vector Drawable-এ রূপান্তরিত হয়েছে", Toast.LENGTH_SHORT).show()
            } catch (_: OutOfMemoryError) {
                Toast.makeText(this, "ফাইলটি অনেক বড়, কনভার্ট করা যায়নি", Toast.LENGTH_LONG).show()
            } catch (e: Throwable) {
                Toast.makeText(this, e.message ?: "কনভার্ট করা যায়নি", Toast.LENGTH_SHORT).show()
            }
        }

        btnUndoConvert.setOnClickListener {
            val oldSvg = previousSvgCode
            if (oldSvg.isNullOrEmpty()) {
                Toast.makeText(this, "ফিরে যাওয়ার মতো আগের SVG নেই", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            previousSvgCode = null
            syncUndoState()
            loadXmlIntoViewAndEditor(oldSvg)
            Toast.makeText(this, "আগের SVG কোডে ফিরে যাওয়া হয়েছে", Toast.LENGTH_SHORT).show()
        }

        btnCopyCode.setOnClickListener {
            val text = activeLargeXmlContent ?: etXmlCode.text?.toString().orEmpty()
            if (text.isBlank()) {
                Toast.makeText(this, "কপি করার মতো কোড নেই", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Vector XML", text))
            Toast.makeText(this, "কোড কপি করা হয়েছে", Toast.LENGTH_SHORT).show()
        }

        btnSaveXml.setOnClickListener {
            val text = activeLargeXmlContent ?: etXmlCode.text?.toString().orEmpty()
            if (text.isBlank()) {
                Toast.makeText(this, "সেভ করার মতো কোড নেই", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            saveXmlLauncher.launch("ic_vector.xml")
        }

        btnJumpTop.setOnClickListener {
            etXmlCode.requestFocus()
            etXmlCode.setSelection(0)
            etXmlCode.scrollTo(0, 0)
        }

        btnJumpBottom.setOnClickListener {
            etXmlCode.requestFocus()
            val len = etXmlCode.text?.length ?: 0
            etXmlCode.setSelection(len)
            val layout = etXmlCode.layout
            if (layout != null) {
                val scrollY = (layout.height - etXmlCode.height + etXmlCode.paddingTop + etXmlCode.paddingBottom)
                    .coerceAtLeast(0)
                etXmlCode.scrollTo(0, scrollY)
            }
        }

        etXmlCode.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!isUpdatingProgrammatically) {
                    activeLargeXmlContent = null
                    vectorPreviewView.renderVectorXml(s?.toString().orEmpty())
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        handleIncomingSvgIntent(intent)
    }
}
