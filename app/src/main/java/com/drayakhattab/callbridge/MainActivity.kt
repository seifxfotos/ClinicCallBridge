package com.drayakhattab.callbridge

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.accessibility.AccessibilityManager
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private val PERMISSIONS_REQ = 101
    private val BG_LOCATION_REQ = 102

    private lateinit var mainActionBtn: Button
    private lateinit var serviceBadgeText: TextView
    private lateinit var serviceSubText: TextView
    private lateinit var permCallsStatus: TextView
    private lateinit var permLocationStatus: TextView
    private lateinit var permAccStatus: TextView
    private lateinit var accActionBtn: Button

    // متغيرات حساب الـ 3 ضغطات المتتالية
    private var tapCount = 0
    private var lastTapTimeMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildModernUi()
        updateUiState()
    }

    private fun buildModernUi() {
        val rootScroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0F172A")) // خلفية داكنة أنيقة
            isFillViewport = true
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 72, 48, 48)
            gravity = Gravity.CENTER_HORIZONTAL
        }

        // العنوان العلوي
        val titleText = TextView(this).apply {
            text = "مركز المزامنة والربط"
            textSize = 24f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        val subtitleText = TextView(this).apply {
            text = "إدارة الاتصال المباشر والموقع وحالة النظام"
            textSize = 14f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 48)
        }

        // كارت الحالة الرئيسي
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 48, 44, 48)
            gravity = Gravity.CENTER
            background = createRoundedBg("#1E293B", 36f, "#334155")
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, 36) }
            layoutParams = params
        }

        serviceBadgeText = TextView(this).apply {
            text = "● متوقف حالياً"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        serviceSubText = TextView(this).apply {
            text = "اضغط على الزر بالأسفل لبدء المزامنة"
            textSize = 13f
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.CENTER
            setPadding(0, 14, 0, 36)
        }

        // الزر الرئيسي (تشغيل بضغطة / إيقاف بـ 3 ضغطات)
        mainActionBtn = Button(this).apply {
            text = "تشغيل الخدمة"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            isAllCaps = false
            setPadding(32, 36, 32, 36)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { handleMainButtonClick() }
        }

        statusCard.addView(serviceBadgeText)
        statusCard.addView(serviceSubText)
        statusCard.addView(mainActionBtn)

        // كارت تفاصيل الصلاحيات والتتبع
        val detailsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 36, 40, 36)
            background = createRoundedBg("#1E293B", 32f, "#334155")
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, 32) }
            layoutParams = params
        }

        val detailsTitle = TextView(this).apply {
            text = "حالة وحدات النظام"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#E2E8F0"))
            setPadding(0, 0, 0, 24)
        }

        permCallsStatus = createStatusRow("وحدة المكالمات والتسجيل")
        permLocationStatus = createStatusRow("وحدة الموقع الجغرافي (GPS)")
        permAccStatus = createStatusRow("وحدة كشف الرد التلقائي")

        accActionBtn = Button(this).apply {
            text = "فتح إعدادات إمكانية الوصول"
            textSize = 14f
            setTextColor(Color.parseColor("#38BDF8"))
            isAllCaps = false
            background = createRoundedBg("#0F172A", 20f, "#38BDF8")
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 24, 0, 0) }
            layoutParams = params
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        detailsCard.addView(detailsTitle)
        detailsCard.addView(permCallsStatus)
        detailsCard.addView(permLocationStatus)
        detailsCard.addView(permAccStatus)
        detailsCard.addView(accActionBtn)

        container.addView(titleText)
        container.addView(subtitleText)
        container.addView(statusCard)
        container.addView(detailsCard)

        rootScroll.addView(container)
        setContentView(rootScroll)
    }

    private fun createStatusRow(label: String): TextView {
        return TextView(this).apply {
            text = label
            textSize = 14f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, 12, 0, 12)
        }
    }

    private fun createRoundedBg(fillHex: String, radius: Float, strokeHex: String? = null): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(Color.parseColor(fillHex))
            if (strokeHex != null) {
                setStroke(2, Color.parseColor(strokeHex))
            }
        }
    }

    private fun handleMainButtonClick() {
        if (!CallBridgeService.isServiceRunning) {
            // تشغيل بضغطة واحدة
            tapCount = 0
            checkPermissionsAndStartService()
        } else {
            // إيقاف بـ 3 ضغطات متتالية
            val now = SystemClock.elapsedRealtime()
            if (now - lastTapTimeMs <= 2000L) {
                tapCount++
            } else {
                tapCount = 1
            }
            lastTapTimeMs = now

            if (tapCount >= 3) {
                tapCount = 0
                stopService(Intent(this, CallBridgeService::class.java))
                CallBridgeService.isServiceRunning = false
                Toast.makeText(this, "تم إيقاف خدمات النظام", Toast.LENGTH_SHORT).show()
                updateUiState()
            } else {
                val remaining = 3 - tapCount
                Toast.makeText(this, "اضغط $remaining مرات أخرى للإيقاف", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateUiState()
    }

    private fun updateUiState() {
        val running = CallBridgeService.isServiceRunning
        val hasCallsPerm = hasCallPermissions()
        val hasLocPerm = hasLocationPermissions()
        val accEnabled = isAccessibilityEnabled()

        if (running) {
            serviceBadgeText.text = "● خدمات النظام نشطة"
            serviceBadgeText.setTextColor(Color.parseColor("#22C55E"))
            serviceSubText.text = "يتم الآن مزامنة المكالمات والموقع وحالة الجهاز في الخلفية\n(لإيقاف الخدمة اضغط 3 مرات متتالية)"
            mainActionBtn.text = "الخدمة قيد التشغيل (اضغط 3 مرات للإيقاف)"
            mainActionBtn.background = createRoundedBg("#15803D", 24f)
        } else {
            serviceBadgeText.text = "● الخدمة متوقفة"
            serviceBadgeText.setTextColor(Color.parseColor("#EF4444"))
            serviceSubText.text = "اضغط ضغطة واحدة لتفعيل جميع وحدات المزامنة"
            mainActionBtn.text = "تشغيل الخدمة الآن"
            mainActionBtn.background = createRoundedBg("#2563EB", 24f)
        }

        permCallsStatus.text = if (hasCallsPerm) "✅ وحدة المكالمات والتسجيل: مفعلة" else "❌ وحدة المكالمات والتسجيل: تحتاج صلاحية"
        permLocationStatus.text = if (hasLocPerm) "✅ وحدة الموقع الجغرافي (GPS): مفعلة" else "❌ وحدة الموقع الجغرافي (GPS): تحتاج صلاحية"
        permAccStatus.text = if (accEnabled) "✅ وحدة كشف الرد التلقائي: مفعلة" else "⚠️ وحدة كشف الرد التلقائي: غير مفعلة"

        accActionBtn.visibility = if (accEnabled) android.view.View.GONE else android.view.View.VISIBLE
    }

    private fun hasCallPermissions(): Boolean {
        val list = listOf(
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.RECORD_AUDIO
        )
        return list.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
    }

    private fun hasLocationPermissions(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabledServices = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_GENERIC)
        return enabledServices.any { it.resolveInfo.serviceInfo.packageName == packageName }
    }

    private fun checkPermissionsAndStartService() {
        val perms = mutableListOf(
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), PERMISSIONS_REQ)
            return
        }

        // طلب صلاحية الموقع في الخلفية لأندرويد 10 فأعلى لضمان استمرار GPS والشاشة مغلقة
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                BG_LOCATION_REQ
            )
            return
        }

        startBridgeService()
    }

    private fun startBridgeService() {
        val serviceIntent = Intent(this, CallBridgeService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        CallBridgeService.isServiceRunning = true
        updateUiState()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSIONS_REQ || requestCode == BG_LOCATION_REQ) {
            if (hasCallPermissions()) {
                startBridgeService()
            } else {
                updateUiState()
            }
        }
    }
}
