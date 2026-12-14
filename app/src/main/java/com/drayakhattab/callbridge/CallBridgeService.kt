package com.drayakhattab.callbridge

import android.app.*
import android.content.Context
import android.content.Intent
import android.media.MediaRecorder
import android.net.Uri
import android.os.*
import android.provider.CallLog
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import kotlin.concurrent.thread

class CallBridgeService : Service() {

    companion object {
        private const val DB_URL = "https://today-2d146-default-rtdb.firebaseio.com"
        private const val UPLOAD_ENDPOINT = "https://catbox.moe/user/api.php"

        @Volatile var activeCommand: JSONObject? = null
        @Volatile var wasOffhook = false
        @Volatile var isCallAnsweredLive = false
        @Volatile var callStartTimeMs = 0L
        @Volatile var answeredStartTimeMs = 0L

        private var mediaRecorder: MediaRecorder? = null
        private var currentAudioFile: File? = null
        @Volatile private var isRecording = false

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