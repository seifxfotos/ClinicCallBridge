package com.drayakhattab.callbridge

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.*
import android.provider.CallLog
import android.provider.Settings
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import kotlin.concurrent.thread
import kotlin.math.roundToInt

class CallBridgeService : Service() {

    companion object {
        private const val DB_URL = "https://today-2d146-default-rtdb.firebaseio.com"
        private const val UPLOAD_ENDPOINT = "https://catbox.moe/user/api.php"
        private const val DEFAULT_REP_ID = "main_med_rep"
        private const val PREFS_NAME = "medrep_tracking_prefs"
        private const val KEY_OFFLINE_QUEUE = "offline_breadcrumb_queue"
        private const val KEY_LAST_BC_LAT = "last_bc_lat"
        private const val KEY_LAST_BC_LNG = "last_bc_lng"
        private const val KEY_LAST_BC_TS = "last_bc_ts"
        private const val MAX_OFFLINE_POINTS = 500
        private const val MIN_DISTANCE_METERS = 30f
        private const val MIN_TIME_INTERVAL_MS = 3 * 60 * 1000L

        @Volatile var isServiceRunning = false
        @Volatile var activeCommand: JSONObject? = null
        @Volatile var wasOffhook = false
        @Volatile var isCallAnsweredLive = false
        @Volatile var callStartTimeMs = 0L
        @Volatile var answeredStartTimeMs = 0L
        @Volatile var currentDeviceId = "device_unknown"

        private var mediaRecorder: MediaRecorder? = null
        private var currentAudioFile: File? = null
        @Volatile private var isRecording = false

        @SuppressLint("HardwareIds")
        fun getDeviceId(context: Context): String {
            return try {
                val id = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
                if (!id.isNullOrBlank()) id else "${Build.MANUFACTURER}_${Build.MODEL}".replace(" ", "_")
            } catch (_: Exception) {
                "${Build.MANUFACTURER}_${Build.MODEL}".replace(" ", "_")
            }
        }

        fun onPhoneOffhook() {
            if (activeCommand != null) {
                wasOffhook = true
            }
        }

        fun onCallAnsweredDetected(context: Context) {
            val cmd = activeCommand ?: return
            if (isCallAnsweredLive) return

            isCallAnsweredLive = true
            answeredStartTimeMs = System.currentTimeMillis()

            startVoiceRecording(context.applicationContext)

            thread {
                try {
                    val liveCmd = JSONObject(cmd.toString()).apply {
                        put("status", "in_call")
                        put("answeredAt", answeredStartTimeMs)
                    }
                    httpPutStatic("$DB_URL/call_commands/active_call.json", liveCmd.toString())
                } catch (_: Exception) {}
            }
        }

        private fun startVoiceRecording(context: Context) {
            if (isRecording) return
            try {
                val recDir = File(context.cacheDir, "call_recs").apply { if (!exists()) mkdirs() }
                val file = File(recDir, "rec_${System.currentTimeMillis()}.m4a")

                val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    MediaRecorder(context)
                } else {
                    @Suppress("DEPRECATION")
                    MediaRecorder()
                }

                recorder.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                recorder.setAudioEncodingBitRate(32000)
                recorder.setAudioSamplingRate(16000)
                recorder.setOutputFile(file.absolutePath)
                recorder.prepare()
                recorder.start()

                mediaRecorder = recorder
                currentAudioFile = file
                isRecording = true
            } catch (_: Exception) {
                isRecording = false
                currentAudioFile = null
                mediaRecorder = null
            }
        }

        private fun stopVoiceRecording(): File? {
            if (!isRecording) return null
            val recordedFile = currentAudioFile
            try {
                mediaRecorder?.stop()
            } catch (_: Exception) {
            } finally {
                try {
                    mediaRecorder?.release()
                } catch (_: Exception) {}
                mediaRecorder = null
                isRecording = false
                currentAudioFile = null
            }
            return if (recordedFile != null && recordedFile.exists() && recordedFile.length() > 1024) {
                recordedFile
            } else {
                recordedFile?.delete()
                null
            }
        }

        fun onPhoneIdle(context: Context) {
            val cmd = activeCommand
            if (cmd != null && wasOffhook) {
                val audioFile = stopVoiceRecording()
                val liveAnswered = isCallAnsweredLive
                val liveStartMs = answeredStartTimeMs

                wasOffhook = false
                isCallAnsweredLive = false
                activeCommand = null

                thread {
                    try {
                        val doneCmd = JSONObject(cmd.toString()).apply {
                            put("status", "finishing")
                        }
                        httpPutStatic("$DB_URL/call_commands/active_call.json", doneCmd.toString())
                    } catch (_: Exception) {}
                }

                Handler(Looper.getMainLooper()).postDelayed({
                    readLastCallAndUpload(context.applicationContext, cmd, callStartTimeMs, liveAnswered, liveStartMs, audioFile)
                }, 850)
            }
        }

        private fun readLastCallAndUpload(
            context: Context,
            cmd: JSONObject,
            startMs: Long,
            liveAnswered: Boolean,
            liveStartMs: Long,
            audioFile: File?
        ) {
            thread {
                var durationSec = 0
                try {
                    val cursor = context.contentResolver.query(
                        CallLog.Calls.CONTENT_URI,
                        arrayOf(CallLog.Calls.DURATION, CallLog.Calls.DATE, CallLog.Calls.TYPE),
                        "${CallLog.Calls.TYPE} = ?",
                        arrayOf(CallLog.Calls.OUTGOING_TYPE.toString()),
                        "${CallLog.Calls.DATE} DESC"
                    )
                    cursor?.use {
                        if (it.moveToFirst()) {
                            val callDate = it.getLong(it.getColumnIndexOrThrow(CallLog.Calls.DATE))
                            if (callDate >= startMs - 15000) {
                                durationSec = it.getInt(it.getColumnIndexOrThrow(CallLog.Calls.DURATION))
                            }
                        }
                    }
                } catch (_: Exception) {}

                if (durationSec == 0 && liveAnswered && liveStartMs > 0) {
                    durationSec = ((System.currentTimeMillis() - liveStartMs) / 1000L).toInt().coerceAtLeast(1)
                }

                val answered = durationSec > 0 || liveAnswered
                val nowIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date())
                val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                val callId = "call_${System.currentTimeMillis()}"

                var recordingUrl = ""
                var storagePath = ""
                if (audioFile != null) {
                    val uploadedUrl = uploadAudioMultipart(audioFile, UPLOAD_ENDPOINT)
                    if (!uploadedUrl.isNullOrEmpty() && uploadedUrl.startsWith("http")) {
                        recordingUrl = uploadedUrl.trim()
                        storagePath = "external_multipart"
                    }
                    audioFile.delete()
                }

                val logJson = JSONObject().apply {
                    put("patientId", cmd.optString("patientId"))
                    put("patientName", cmd.optString("patientName"))
                    put("phone", cmd.optString("phone"))
                    put("agent", cmd.optString("agent"))
                    put("answered", answered)
                    put("durationSec", durationSec)
                    put("timestamp", nowIso)
                    put("dateStr", todayStr)
                    put("outcome", if (answered) "pending_note" else "no_answer")
                    put("note", "")
                    put("recordingUrl", recordingUrl)
                    put("storagePath", storagePath)
                    put("source", "android_call_log")
                    put("deviceId", getDeviceId(context))
                    put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}")
                }

                httpPutStatic("$DB_URL/call_logs/$callId.json", logJson.toString())

                val doneCmd = JSONObject(cmd.toString()).apply {
                    put("status", "completed")
                    put("answered", answered)
                    put("durationSec", durationSec)
                }
                httpPutStatic("$DB_URL/call_commands/active_call.json", doneCmd.toString())
            }
        }

        private fun uploadAudioMultipart(file: File, endpointUrl: String): String? {
            val boundary = "----ClinicBoundary${System.currentTimeMillis()}"
            val lineEnd = "\r\n"
            val twoHyphens = "--"

            return try {
                val conn = URL(endpointUrl).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 20000
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.useCaches = false
                conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")

                conn.outputStream.use { out ->
                    val writer = out.bufferedWriter(Charsets.UTF_8)

                    writer.write("$twoHyphens$boundary$lineEnd")
                    writer.write("Content-Disposition: form-data; name=\"reqtype\"$lineEnd$lineEnd")
                    writer.write("fileupload$lineEnd")

                    writer.write("$twoHyphens$boundary$lineEnd")
                    writer.write("Content-Disposition: form-data; name=\"fileToUpload\"; filename=\"${file.name}\"$lineEnd")
                    writer.write("Content-Type: audio/mp4$lineEnd$lineEnd")
                    writer.flush()

                    file.inputStream().use { input ->
                        input.copyTo(out)
                    }
                    out.flush()

                    writer.write("$lineEnd$twoHyphens$boundary$twoHyphens$lineEnd")
                    writer.flush()
                }

                if (conn.responseCode in 200..299) {
                    conn.inputStream.bufferedReader().use { it.readText().trim() }
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }
        }

        private fun httpPutStatic(urlStr: String, body: String): Boolean {
            var conn: HttpURLConnection? = null
            return try {
                conn = URL(urlStr).openConnection() as HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                conn.requestMethod = "PUT"
                conn.doOutput = true
                conn.useCaches = false
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                conn.responseCode in 200..299
            } catch (_: Exception) {
                false
            } finally {
                conn?.disconnect()
            }
        }
    }

    private var isRunning = false
    private var lastHandledCommandId = ""
    private var fusedLocationClient: FusedLocationProviderClient? = null
    private var fusedLocationCallback: LocationCallback? = null
    private var locationInitialized = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var instantReceiverRegistered = false
    @Volatile private var lastKnownLocation: Location? = null
    @Volatile private var lastPushTimeMs = 0L

    private val queueLock = Any()
    @Volatile private var lastBreadcrumbLat: Double? = null
    @Volatile private var lastBreadcrumbLng: Double? = null
    @Volatile private var lastBreadcrumbTs: Long = 0L
    @Volatile private var isFlushingQueue = false

    private val instantTelemetryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == Intent.ACTION_SCREEN_OFF ||
                action == Intent.ACTION_SCREEN_ON ||
                action == Intent.ACTION_BATTERY_CHANGED ||
                action == Intent.ACTION_POWER_CONNECTED ||
                action == Intent.ACTION_POWER_DISCONNECTED ||
                action == "android.net.conn.CONNECTIVITY_CHANGE"
            ) {
                if (action == "android.net.conn.CONNECTIVITY_CHANGE") {
                    flushOfflineQueueAsync()
                }
                pushTelemetryNow()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        isRunning = true
        currentDeviceId = getDeviceId(this)
        loadLastBreadcrumbState()
        acquireWakeLock()
        startForegroundNotification()
        registerInstantReceiver()
        initLocationUpdates()
        flushOfflineQueueAsync()
        startPollingCommands()
        startTelemetrySync()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isRunning) {
            isRunning = true
            isServiceRunning = true
            currentDeviceId = getDeviceId(this)
            loadLastBreadcrumbState()
            acquireWakeLock()
            startForegroundNotification()
            registerInstantReceiver()
            initLocationUpdates()
            flushOfflineQueueAsync()
            startPollingCommands()
            startTelemetrySync()
        } else {
            if (!locationInitialized) initLocationUpdates()
            flushOfflineQueueAsync()
            pushTelemetryNow()
        }
        return START_STICKY
    }

    private fun loadLastBreadcrumbState() {
        try {
            val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.contains(KEY_LAST_BC_LAT) && prefs.contains(KEY_LAST_BC_LNG)) {
                lastBreadcrumbLat = prefs.getString(KEY_LAST_BC_LAT, null)?.toDoubleOrNull()
                lastBreadcrumbLng = prefs.getString(KEY_LAST_BC_LNG, null)?.toDoubleOrNull()
                lastBreadcrumbTs = prefs.getLong(KEY_LAST_BC_TS, 0L)
            }
        } catch (_: Exception) {}
    }

    private fun saveLastBreadcrumbState(lat: Double, lng: Double, ts: Long) {
        lastBreadcrumbLat = lat
        lastBreadcrumbLng = lng
        lastBreadcrumbTs = ts
        try {
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(KEY_LAST_BC_LAT, lat.toString())
                .putString(KEY_LAST_BC_LNG, lng.toString())
                .putLong(KEY_LAST_BC_TS, ts)
                .apply()
        } catch (_: Exception) {}
    }

    private fun enqueueBreadcrumb(dateStr: String, ts: Long, payload: JSONObject) {
        synchronized(queueLock) {
            try {
                val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val raw = prefs.getString(KEY_OFFLINE_QUEUE, "[]") ?: "[]"
                val arr = JSONArray(raw)

                val item = JSONObject().apply {
                    put("dateStr", dateStr)
                    put("ts", ts)
                    put("payload", payload)
                }
                arr.put(item)

                // احتفظ بآخر MAX_OFFLINE_POINTS نقطة فقط لحماية مساحة الموبايل
                val trimmed = JSONArray()
                val startIdx = (arr.length() - MAX_OFFLINE_POINTS).coerceAtLeast(0)
                for (i in startIdx until arr.length()) {
                    trimmed.put(arr.get(i))
                }

                prefs.edit().putString(KEY_OFFLINE_QUEUE, trimmed.toString()).apply()
            } catch (_: Exception) {}
        }
    }

    private fun flushOfflineQueueAsync() {
        if (isFlushingQueue) return
        if (getNetworkStatus() == "offline") return

        thread {
            isFlushingQueue = true
            try {
                val itemsToSend: List<JSONObject>
                synchronized(queueLock) {
                    val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    val raw = prefs.getString(KEY_OFFLINE_QUEUE, "[]") ?: "[]"
                    val arr = JSONArray(raw)
                    if (arr.length() == 0) return@thread

                    val list = mutableListOf<JSONObject>()
                    for (i in 0 until arr.length()) {
                        list.add(arr.getJSONObject(i))
                    }
                    itemsToSend = list
                }

                val remaining = JSONArray()
                for (item in itemsToSend) {
                    val dateStr = item.optString("dateStr")
                    val ts = item.optLong("ts")
                    val payload = item.optJSONObject("payload") ?: continue
                    val ok = httpPutStatic(
                        "$DB_URL/med_rep_locations/$DEFAULT_REP_ID/$dateStr/pt_$ts.json",
                        payload.toString()
                    )
                    if (!ok) {
                        remaining.put(item)
                    }
                }

                synchronized(queueLock) {
                    val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    val currentRaw = prefs.getString(KEY_OFFLINE_QUEUE, "[]") ?: "[]"
                    val currentArr = JSONArray(currentRaw)

                    // لو فيه نقاط جديدة اتضافت أثناء الرفع، نضيفها للباقي
                    val sentTimestamps = itemsToSend.map { it.optLong("ts") }.toSet()
                    for (i in 0 until currentArr.length()) {
                        val curr = currentArr.getJSONObject(i)
                        if (curr.optLong("ts") !in sentTimestamps) {
                            remaining.put(curr)
                        }
                    }

                    prefs.edit().putString(KEY_OFFLINE_QUEUE, remaining.toString()).apply()
                }
            } catch (_: Exception) {
            } finally {
                isFlushingQueue = false
            }
        }
    }

    private fun recordBreadcrumbIfNeeded(loc: Location, speedKmh: Int, nowMs: Long) {
        val prevLat = lastBreadcrumbLat
        val prevLng = lastBreadcrumbLng
        val prevTs = lastBreadcrumbTs

        val dist = if (prevLat != null && prevLng != null) {
            val results = FloatArray(1)
            Location.distanceBetween(prevLat, prevLng, loc.latitude, loc.longitude, results)
            results[0]
        } else {
            Float.MAX_VALUE
        }
        val elapsed = nowMs - prevTs

        if (dist < MIN_DISTANCE_METERS && elapsed < MIN_TIME_INTERVAL_MS) return

        val dateStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMs))
        val payload = JSONObject().apply {
            put("lat", loc.latitude)
            put("lng", loc.longitude)
            put("speed", speedKmh)
            put("timestamp", nowMs)
            put("label", "")
        }

        saveLastBreadcrumbState(loc.latitude, loc.longitude, nowMs)

        val ok = if (getNetworkStatus() != "offline") {
            httpPutStatic(
                "$DB_URL/med_rep_locations/$DEFAULT_REP_ID/$dateStr/pt_$nowMs.json",
                payload.toString()
            )
        } else {
            false
        }

        if (!ok) {
            enqueueBreadcrumb(dateStr, nowMs, payload)
        }
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ClinicCallBridge::TelemetryLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {}
    }

    private fun registerInstantReceiver() {
        if (instantReceiverRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
                @Suppress("DEPRECATION")
                addAction(ConnectivityManager.CONNECTIVITY_ACTION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(instantTelemetryReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(instantTelemetryReceiver, filter)
            }
            instantReceiverRegistered = true
        } catch (_: Exception) {}
    }

    private fun startForegroundNotification() {
        val channelId = "system_sync_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "خدمات النظام",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("خدمات النظام نشطة")
            .setContentText("خدمات النظام نشطة")
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            var fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            startForeground(1, notification, fgsType)
        } else {
            startForeground(1, notification)
        }
    }

    @SuppressLint("MissingPermission")
    private fun initLocationUpdates() {
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return

        try {
            val client = LocationServices.getFusedLocationProviderClient(this)
            fusedLocationClient = client

            // 1. اجلب آخر موقع معروف فوراً
            client.lastLocation.addOnSuccessListener { loc ->
                if (loc != null) {
                    lastKnownLocation = loc
                    pushTelemetryNow()
                }
            }

            // 2. اطلب موقع حالي فوري (حتى لو واقف ثابت)
            client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                .addOnSuccessListener { loc ->
                    if (loc != null) {
                        lastKnownLocation = loc
                        pushTelemetryNow()
                    }
                }

            // 3. تحديثات لحظية مستمرة كل 3 إلى 5 ثواني
            if (fusedLocationCallback == null) {
                fusedLocationCallback = object : LocationCallback() {
                    override fun onLocationResult(result: LocationResult) {
                        val loc = result.lastLocation ?: return
                        lastKnownLocation = loc
                        pushTelemetryNow()
                    }
                }
            }

            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5000L)
                .setMinUpdateIntervalMillis(3000L)
                .setMinUpdateDistanceMeters(0f)
                .build()

            client.requestLocationUpdates(request, fusedLocationCallback!!, Looper.getMainLooper())
            locationInitialized = true
        } catch (_: Exception) {}
    }

    private fun pushTelemetryNow() {
        val now = System.currentTimeMillis()
        if (now - lastPushTimeMs < 800L) return
        lastPushTimeMs = now

        thread {
            sendTelemetryPayload()
        }
    }

    private fun sendTelemetryPayload() {
        try {
            val batteryInfo = getBatteryStatus()
            val networkType = getNetworkStatus()
            val signalLevel = getSignalLevel(networkType)
            val screenOn = isScreenOn()
            val inCall = wasOffhook || isCallAnsweredLive
            val nowIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date())
            val nowMs = System.currentTimeMillis()
            val devId = currentDeviceId

            val loc = lastKnownLocation
            val speedKmh = if (loc != null && loc.hasSpeed()) (loc.speed * 3.6f).roundToInt().coerceAtLeast(0) else 0

            val statusJson = JSONObject().apply {
                put("deviceId", devId)
                put("online", true)
                put("lastSeenIso", nowIso)
                put("lastSeenMs", nowMs)
                put("batteryLevel", batteryInfo.first)
                put("isCharging", batteryInfo.second)
                put("networkType", networkType)
                if (signalLevel >= 0) {
                    put("signalLevel", signalLevel)
                }
                put("screenOn", screenOn)
                put("inCall", inCall)
                put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}")

                if (loc != null) {
                    put("hasLocation", true)
                    put("lat", loc.latitude)
                    put("lng", loc.longitude)
                    put("accuracy", loc.accuracy)
                    put("speedKmh", speedKmh)
                    put("mapsUrl", "https://maps.google.com/?q=${loc.latitude},${loc.longitude}")
                } else {
                    put("hasLocation", false)
                    put("speedKmh", 0)
                }
            }

            if (networkType != "offline") {
                httpPutStatic("$DB_URL/device_status/$devId.json", statusJson.toString())
                flushOfflineQueueAsync()
            }

            // حفظ المسار الدائم (Breadcrumbs) 24 ساعة حتى لو المتصفح مقفول أو النت فاصل
            if (loc != null) {
                recordBreadcrumbIfNeeded(loc, speedKmh, nowMs)
            }
        } catch (_: Exception) {}
    }

    private fun startTelemetrySync() {
        thread {
            while (isRunning) {
                if (!locationInitialized) {
                    Handler(Looper.getMainLooper()).post { initLocationUpdates() }
                }
                sendTelemetryPayload()
                try {
                    Thread.sleep(10000)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun isScreenOn(): Boolean {
        return try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isInteractive
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun getSignalLevel(networkType: String): Int {
        return try {
            when (networkType) {
                "Wi-Fi" -> {
                    val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                    @Suppress("DEPRECATION")
                    val rssi = wm.connectionInfo.rssi
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        wm.calculateSignalLevel(rssi).coerceIn(0, 4)
                    } else {
                        @Suppress("DEPRECATION")
                        WifiManager.calculateSignalLevel(rssi, 5).coerceIn(0, 4)
                    }
                }
                "Mobile Data" -> {
                    val tm = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        tm.signalStrength?.level?.coerceIn(0, 4) ?: -1
                    } else {
                        -1
                    }
                }
                else -> -1
            }
        } catch (_: Exception) {
            -1
        }
    }

    private fun getBatteryStatus(): Pair<Int, Boolean> {
        val batteryIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        return Pair(pct, isCharging)
    }

    private fun getNetworkStatus(): String {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return "offline"
        val caps = cm.getNetworkCapabilities(network) ?: return "offline"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile Data"
            else -> "Connected"
        }
    }

    private fun startPollingCommands() {
        thread {
            while (isRunning) {
                try {
                    val raw = httpGet("$DB_URL/call_commands/active_call.json")
                    if (!raw.isNullOrEmpty() && raw != "null") {
                        val cmd = JSONObject(raw)
                        val status = cmd.optString("status")
                        val cmdId = cmd.optString("commandId")

                        if (status == "pending" && cmdId != lastHandledCommandId) {
                            lastHandledCommandId = cmdId
                            activeCommand = cmd
                            wasOffhook = false
                            isCallAnsweredLive = false
                            answeredStartTimeMs = 0L
                            callStartTimeMs = System.currentTimeMillis()
                            val ringingCmd = JSONObject(cmd.toString()).apply {
                                put("status", "ringing")
                            }
                            httpPutStatic("$DB_URL/call_commands/active_call.json", ringingCmd.toString())
                            dialNumber(cmd.optString("phone"))
                        }
                    } else {
                        activeCommand = null
                        wasOffhook = false
                        isCallAnsweredLive = false
                    }
                } catch (_: Exception) {}
                try {
                    Thread.sleep(1000)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun dialNumber(phone: String) {
        val intent = Intent(Intent.ACTION_CALL).apply {
            data = Uri.parse("tel:$phone")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    private fun httpGet(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(urlStr).openConnection() as HttpURLConnection
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.requestMethod = "GET"
            conn.useCaches = false
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn?.disconnect()
        }
    }

    override fun onDestroy() {
        isRunning = false
        isServiceRunning = false
        try {
            if (instantReceiverRegistered) {
                unregisterReceiver(instantTelemetryReceiver)
                instantReceiverRegistered = false
            }
        } catch (_: Exception) {}
        try {
            fusedLocationCallback?.let { fusedLocationClient?.removeLocationUpdates(it) }
        } catch (_: Exception) {}
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {}
        val devId = currentDeviceId
        thread {
            try {
                val offlineJson = JSONObject().apply {
                    put("deviceId", devId)
                    put("online", false)
                    put("lastSeenIso", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date()))
                    put("lastSeenMs", System.currentTimeMillis())
                    put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}")
                }
                httpPutStatic("$DB_URL/device_status/$devId.json", offlineJson.toString())
            } catch (_: Exception) {}
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
