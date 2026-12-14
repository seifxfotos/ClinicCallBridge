package com.drayakhattab.callbridge

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private val PERMISSIONS_REQ = 101
    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
        }

        statusText = TextView(this).apply {
            text = "نظام ربط مكالمات عيادة د. آية خطاب\nاضغط تفعيل لإعطاء الصلاحيات وتشغيل الخدمة في الخلفية"
            textSize = 16f
            setPadding(0, 0, 0, 32)
        }

        val startBtn = Button(this).apply {
            text = "تفعيل وتشغيل الربط الآن"
            setOnClickListener { checkAndStartService() }
        }

        layout.addView(statusText)
        layout.addView(startBtn)
        setContentView(layout)

        checkAndStartService()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSIONS_REQ) {
            checkAndStartService()
        }
    }

    private fun checkAndStartService() {
        val perms = mutableListOf(
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), PERMISSIONS_REQ)
        } else {
            val serviceIntent = Intent(this, CallBridgeService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
            statusText.text = "✅ التطبيق متصل بقاعدة البيانات وجاهز لاستقبال أوامر الاتصال من الموقع!"
        }
    }
}
