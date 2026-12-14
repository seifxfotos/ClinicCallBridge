package com.drayakhattab.callbridge

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private val PERMISSIONS_REQ = 101
    private lateinit var statusText: TextView
    private lateinit var accBtn: Button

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
            text = "1. تفعيل الصلاحيات وتشغيل الربط"
            setOnClickListener { checkAndStartService() }
        }

        accBtn = Button(this).apply {
            text = "2. تفعيل كشف الرد وتسجيل المكالمات (Accessibility)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        layout.addView(statusText)
        layout.addView(startBtn)
        layout.addView(accBtn)
        setContentView(layout)

        checkAndStartService()
    }

    override fun onResume() {
        super.onResume()
        updateUiStatus()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSIONS_REQ) {
            checkAndStartService()
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabledServices = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_GENERIC)
        return enabledServices.any { it.resolveInfo.serviceInfo.packageName == packageName }
    }

    private fun updateUiStatus() {
        val accActive = isAccessibilityEnabled()
        if (accActive) {
            accBtn.text = "✅ خدمة كشف الرد وتسجيل المكالمات مفعلة"
            statusText.text = "✅ التطبيق متصل بالكامل: جاهز للاتصال، كشف لحظة الرد، وتسجيل المكالمات ورفعها تلقائياً!"
        } else {
            accBtn.text = "⚠️ اضغط هنا لتفعيل خدمة كشف الرد والتسجيل"
            statusText.text = "⚠️ التطبيق متصل، لكن يرجى تفعيل خيار (Clinic Call Bridge) من إعدادات إمكانية الوصول لاكتشاف لحظة الرد وتسجيل المكالمة."
        }
    }

    private fun checkAndStartService() {
        val perms = mutableListOf(
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.RECORD_AUDIO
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
            updateUiStatus()
        }
    }
}
