package com.abd.xmlviewer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.method.ScrollingMovementMethod
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.abd.xmlviewer.nativebridge.VTracerNative
import java.util.concurrent.Executors
import androidx.activity.enableEdgeToEdge
import com.abd.xmlviewer.applyRootSystemBarsInsets

class SvgViewerActivity : AppCompatActivity() {

    private lateinit var etSvgCode: EditText
    private lateinit var svgPreviewView: VectorPreviewView
    private var isUpdatingProgrammatically = false

    private var selectedImageBytes: ByteArray? = null
    private var selectedFileName: String = "traced_vector.svg"
    private val tracerExecutor = Executors.newSingleThreadExecutor()

    private val imagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            try {
                val bytes = contentResolver.openInputStream(it)?.use { input -> input.readBytes() }
                if (bytes == null || bytes.isEmpty()) {
                    Toast.makeText(this, "ছবি পড়া যায়নি", Toast.LENGTH_SHORT).show()
                    return@let
                }
                selectedImageBytes = bytes
                val baseName = it.lastPathSegment
                    ?.substringAfterLast('/')
                    ?.substringAfterLast(':')
                    ?.substringBeforeLast('.')
                    ?.takeIf { name -> name.isNotBlank() }
                    ?: "traced_vector"
                selectedFileName = "$baseName.svg"

                updateCodeAndPreview("<!-- PNG/WebP লোড হয়েছে (${bytes.size} bytes)। Convert চাপুন -->")
                Toast.makeText(this, "ছবি সিলেক্ট হয়েছে", Toast.LENGTH_SHORT).show()
            } catch (_: Throwable) {
                Toast.makeText(this, "ছবি পড়া যায়নি", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val saveSvgLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("image/svg+xml")
    ) { uri: Uri? ->
        uri?.let {
            try {
                contentResolver.openOutputStream(it)?.use { out ->
                    out.write(etSvgCode.text.toString().toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(this, "SVG ফাইল সেভ হয়েছে", Toast.LENGTH_SHORT).show()
            } catch (_: Throwable) {
                Toast.makeText(this, "সেভ করতে সমস্যা হয়েছে", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateCodeAndPreview(text: String) {
        isUpdatingProgrammatically = true
        etSvgCode.setText(text)
        etSvgCode.setSelection(0)
        etSvgCode.scrollTo(0, 0)
        isUpdatingProgrammatically = false
        svgPreviewView.post {
            svgPreviewView.renderVectorXml(text)
        }
    }

    private fun getClipboardText(): String? {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).coerceToText(this)?.toString()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_svg_viewer)
        applyRootSystemBarsInsets(includeIme = true)

        val btnSvgUpload = findViewById<Button>(R.id.btnSvgUpload)
        val btnSvgClear = findViewById<Button>(R.id.btnSvgClear)
        val btnSvgPaste = findViewById<Button>(R.id.btnSvgPaste)
        val btnSvgConvert = findViewById<Button>(R.id.btnSvgConvert)
        val btnSvgCopy = findViewById<Button>(R.id.btnSvgCopy)
        val btnSvgSave = findViewById<Button>(R.id.btnSvgSave)
        val btnSvgJumpTop = findViewById<Button>(R.id.btnSvgJumpTop)
        val btnSvgJumpBottom = findViewById<Button>(R.id.btnSvgJumpBottom)

        etSvgCode = findViewById(R.id.etSvgCode)
        svgPreviewView = findViewById(R.id.svgPreviewView)
        etSvgCode.movementMethod = ScrollingMovementMethod.getInstance()

        intent?.getStringExtra("EXTRA_SVG_CODE")?.let { initialCode ->
            if (initialCode.isNotBlank()) {
                updateCodeAndPreview(initialCode)
            }
        }

        btnSvgUpload.setOnClickListener {
            imagePickerLauncher.launch(arrayOf("image/png", "image/webp"))
        }

        btnSvgClear.setOnClickListener {
            selectedImageBytes = null
            updateCodeAndPreview("")
        }

        btnSvgPaste.setOnClickListener {
            val pasted = getClipboardText()
            if (pasted.isNullOrBlank()) {
                Toast.makeText(this, "ক্লিপবোর্ডে কোনো SVG কোড নেই", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            updateCodeAndPreview(pasted)
            Toast.makeText(this, "SVG কোড পেস্ট করা হয়েছে", Toast.LENGTH_SHORT).show()
        }

        btnSvgConvert.setOnClickListener {
            val bytes = selectedImageBytes
            if (bytes == null || bytes.isEmpty()) {
                Toast.makeText(this, "আগে একটি PNG বা WebP ছবি সিলেক্ট করুন", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            btnSvgConvert.isEnabled = false
            btnSvgConvert.text = "Tracing..."

            tracerExecutor.execute {
                val svgResult = try {
                    VTracerNative.tracePngBytesToSvg(bytes, "spline", 6).orEmpty()
                } catch (_: Throwable) {
                    ""
                }

                runOnUiThread {
                    btnSvgConvert.isEnabled = true
                    btnSvgConvert.text = "Convert"

                    if (svgResult.isBlank()) {
                        Toast.makeText(this, "SVG তৈরি করা যায়নি", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    updateCodeAndPreview(svgResult)
                    val hasPath = svgResult.contains("<path")
                    Toast.makeText(
                        this,
                        if (hasPath) "SVG তৈরি হয়েছে (path পাওয়া গেছে)" else "SVG এসেছে (fallback/খালি হতে পারে)",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        btnSvgCopy.setOnClickListener {
            val text = etSvgCode.text?.toString().orEmpty()
            if (text.isBlank()) {
                Toast.makeText(this, "কপি করার মতো কোড নেই", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("SVG", text))
            Toast.makeText(this, "SVG কোড কপি করা হয়েছে", Toast.LENGTH_SHORT).show()
        }

        btnSvgSave.setOnClickListener {
            val text = etSvgCode.text?.toString().orEmpty()
            if (text.isBlank()) {
                Toast.makeText(this, "সেভ করার মতো কোড নেই", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            saveSvgLauncher.launch(selectedFileName)
        }

        btnSvgJumpTop.setOnClickListener {
            etSvgCode.requestFocus()
            etSvgCode.setSelection(0)
            etSvgCode.scrollTo(0, 0)
        }

        btnSvgJumpBottom.setOnClickListener {
            etSvgCode.requestFocus()
            val len = etSvgCode.text?.length ?: 0
            etSvgCode.setSelection(len)
            val layout = etSvgCode.layout
            if (layout != null) {
                val scrollY = (layout.height - etSvgCode.height + etSvgCode.paddingTop + etSvgCode.paddingBottom)
                    .coerceAtLeast(0)
                etSvgCode.scrollTo(0, scrollY)
            }
        }

        etSvgCode.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!isUpdatingProgrammatically) {
                    svgPreviewView.renderVectorXml(s?.toString().orEmpty())
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    override fun onDestroy() {
        tracerExecutor.shutdown()
        super.onDestroy()
    }
}
