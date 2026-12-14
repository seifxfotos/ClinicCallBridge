package com.drayakhattab.callbridge

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.*
import android.provider.CallLog
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import kotlin.concurrent.thread

class CallBridgeService : Service() {

    companion object {
        private const val DB_URL = "https://today-2d146-default-rtdb.firebaseio.com"
        @Volatile var activeCommand: JSONObject? = null
        @Volatile var wasOffhook = false
        @Volatile var callStartTimeMs = 0L

        fun onPhoneOffhook() {
            if (activeCommand != null) {
                wasOffhook = true
            }
        }

        fun onPhoneIdle(context: Context) {
            val cmd = activeCommand
            if (cmd != null && wasOffhook) {
                wasOffhook = false
                activeCommand = null
                // إيقاف شريط الاتصال في الموقع فوراً
                thread {
                    try {
                        val doneCmd = JSONObject(cmd.toString()).apply {
                            put("status", "finishing")
                        }
                        httpPutStatic("$DB_URL/call_commands/active_call.json", doneCmd.toString())
                    } catch (_: Exception) {}
                }
                // قراءة سجل المكالمات بعد 800 ملي ثانية فقط ليتمكن النظام من كتابة السجل
                Handler(Looper.getMainLooper()).postDelayed({
                    readLastCallAndUpload(context.applicationContext, cmd, callStartTimeMs)
                }, 800)
            }
        }

        private fun readLastCallAndUpload(context: Context, cmd: JSONObject, startMs: Long) {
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

                val answered = durationSec > 0
                val nowIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date())
                val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                val callId = "call_${System.currentTimeMillis()}"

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
                    put("source", "android_call_log")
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

        private fun httpPutStatic(urlStr: String, body: String) {
            val conn = URL(urlStr).openConnection() as HttpURLConnection
            conn.requestMethod = "PUT"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toByteArray()) }
            conn.responseCode
        }
    }

    private var isRunning = false
    private var lastHandledCommandId = ""

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        isRunning = true
        startPollingCommands()
    }

    private fun startForegroundNotification() {
        val channelId = "clinic_call_bridge"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "Clinic Call Bridge", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("كول سنتر عيادة د. آية")
            .setContentText("متصل وجاهز لتسجيل المكالمات تلقائياً")
            .setSmallIcon(android.R.drawable.sym_action_call)
            .build()
        startForeground(1, notification)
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
                    }
                } catch (_: Exception) {}
                Thread.sleep(1000)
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
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
