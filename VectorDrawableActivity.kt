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
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class VectorDrawableActivity : AppCompatActivity() {

    private lateinit var etXmlCode: EditText
    private lateinit var vectorPreviewView: VectorPreviewView
    private var isUpdatingProgrammatically = false

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            try {
                contentResolver.openInputStream(it)?.use { input ->
                    val content = input.bufferedReader().readText()
                    setEditorTextSafe(content)
                    vectorPreviewView.renderVectorXml(content)
                }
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
                contentResolver.openOutputStream(it)?.use { out ->
                    out.write(etXmlCode.text.toString().toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(this, "XML ফাইল সেভ হয়েছে", Toast.LENGTH_SHORT).show()
            } catch (_: Throwable) {
                Toast.makeText(this, "সেভ করতে সমস্যা হয়েছে", Toast.LENGTH_SHORT).show()
            }
        }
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_vector_drawable)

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
        val btnCopyCode = findViewById<Button>(R.id.btnCopyCode)
        val btnSaveXml = findViewById<Button>(R.id.btnSaveXml)
        val btnJumpTop = findViewById<Button>(R.id.btnJumpTop)
        val btnJumpBottom = findViewById<Button>(R.id.btnJumpBottom)

        etXmlCode = findViewById(R.id.etXmlCode)
        vectorPreviewView = findViewById(R.id.vectorPreviewView)

        etXmlCode.movementMethod = ScrollingMovementMethod.getInstance()

        btnUploadXml.setOnClickListener {
            filePickerLauncher.launch(arrayOf("text/xml", "application/xml", "image/svg+xml", "*/*"))
        }

        btnClear.setOnClickListener {
            setEditorTextSafe("")
            vectorPreviewView.renderVectorXml("")
        }

        btnPasteCode.setOnClickListener {
            val pasted = getClipboardText()
            if (pasted.isNullOrBlank()) {
                Toast.makeText(this, "ক্লিপবোর্ডে কোনো কোড নেই", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            setEditorTextSafe(pasted)
            vectorPreviewView.renderVectorXml(pasted)
            Toast.makeText(this, "কোড পেস্ট করা হয়েছে", Toast.LENGTH_SHORT).show()
        }

        btnConvertSvg.setOnClickListener {
            val raw = etXmlCode.text?.toString().orEmpty()
            try {
                val convertedVector = SvgToVectorConverter.convert(raw)
                setEditorTextSafe(convertedVector)
                vectorPreviewView.renderVectorXml(convertedVector)
                Toast.makeText(this, "Vector Drawable-এ রূপান্তরিত হয়েছে", Toast.LENGTH_SHORT).show()
            } catch (e: Throwable) {
                Toast.makeText(this, e.message ?: "কনভার্ট করা যায়নি", Toast.LENGTH_SHORT).show()
            }
        }

        btnCopyCode.setOnClickListener {
            val text = etXmlCode.text?.toString().orEmpty()
            if (text.isBlank()) {
                Toast.makeText(this, "কপি করার মতো কোড নেই", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Vector XML", text))
            Toast.makeText(this, "কোড কপি করা হয়েছে", Toast.LENGTH_SHORT).show()
        }

        btnSaveXml.setOnClickListener {
            val text = etXmlCode.text?.toString().orEmpty()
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
                    vectorPreviewView.renderVectorXml(s?.toString().orEmpty())
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }
}
