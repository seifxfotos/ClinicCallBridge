package com.drayakhattab.callbridge

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class CallAccessibilityService : AccessibilityService() {

    private val timerRegex = Regex("^\\d{1,2}:\\d{2}(:\\d{2})?$")
    private var lastScanMs = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (CallBridgeService.activeCommand == null || !CallBridgeService.wasOffhook) return
        if (CallBridgeService.isCallAnsweredLive) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastScanMs < 250L) return
        lastScanMs = now

        val root = rootInActiveWindow ?: return
        try {
            val pkg = root.packageName?.toString()?.lowercase() ?: ""

            // التأكد أن الشاشة الحالية تخص تطبيق الاتصال أو شاشة المكالمة
            val isDialerScreen = pkg.contains("dialer") ||
                    pkg.contains("incallui") ||
                    pkg.contains("telecom") ||
                    pkg.contains("contacts") ||
                    pkg.contains("phone")

            if (!isDialerScreen) return

            if (containsActiveCallTimer(root)) {
                CallBridgeService.onCallAnsweredDetected(applicationContext)
            }
        } finally {
            try {
                root.recycle()
            } catch (_: Exception) {}
        }
    }

    private fun containsActiveCallTimer(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        try {
            val txt = node.text?.toString()?.trim() ?: ""
            if (txt.isNotEmpty() && timerRegex.matches(txt)) {
                return true
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i)
                if (child != null) {
                    try {
                        if (containsActiveCallTimer(child)) {
                            return true
                        }
                    } finally {
                        try {
                            child.recycle()
                        } catch (_: Exception) {}
                    }
                }
            }
            return false
        } catch (_: Exception) {
            return false
        }
    }

    override fun onInterrupt() {}
}