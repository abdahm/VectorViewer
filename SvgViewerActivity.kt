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

class SvgViewerActivity : AppCompatActivity() {

    private lateinit var etSvgCode: EditText
    private lateinit var svgPreviewView: VectorPreviewView
    private var isUpdatingProgrammatically = false

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            try {
                contentResolver.openInputStream(it)?.use { input ->
                    val content = input.bufferedReader().readText()
                    updateCodeAndPreview(content)
                }
            } catch (_: Throwable) {
                Toast.makeText(this, "SVG ফাইল পড়া যায়নি", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val saveXmlLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/xml")
    ) { uri: Uri? ->
        uri?.let {
            try {
                contentResolver.openOutputStream(it)?.use { out ->
                    out.write(etSvgCode.text.toString().toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(this, "XML ফাইল সেভ হয়েছে", Toast.LENGTH_SHORT).show()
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
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_svg_viewer)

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
            filePickerLauncher.launch(arrayOf("image/svg+xml", "text/xml", "application/xml", "*/*"))
        }

        btnSvgClear.setOnClickListener {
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
            val raw = etSvgCode.text?.toString().orEmpty()
            try {
                val converted = SvgToVectorConverter.convert(raw)
                updateCodeAndPreview(converted)
                Toast.makeText(this, "Vector Drawable-এ রূপান্তরিত হয়েছে", Toast.LENGTH_SHORT).show()
            } catch (e: Throwable) {
                Toast.makeText(this, e.message ?: "কনভার্ট করা যায়নি", Toast.LENGTH_SHORT).show()
            }
        }

        btnSvgCopy.setOnClickListener {
            val text = etSvgCode.text?.toString().orEmpty()
            if (text.isBlank()) {
                Toast.makeText(this, "কপি করার মতো কোড নেই", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("SVG / Vector XML", text))
            Toast.makeText(this, "কোড কপি করা হয়েছে", Toast.LENGTH_SHORT).show()
        }

        btnSvgSave.setOnClickListener {
            val text = etSvgCode.text?.toString().orEmpty()
            if (text.isBlank()) {
                Toast.makeText(this, "সেভ করার মতো কোড নেই", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            saveXmlLauncher.launch("converted_vector.xml")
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
}
