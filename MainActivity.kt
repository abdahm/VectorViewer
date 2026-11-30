package com.abd.xmlviewer

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        findViewById<Button>(R.id.btnOpenVector).setOnClickListener {
            startActivity(Intent(this, VectorDrawableActivity::class.java))
        }

        findViewById<Button>(R.id.btnOpenSvg).setOnClickListener {
            startActivity(Intent(this, SvgViewerActivity::class.java))
        }
    }
}
