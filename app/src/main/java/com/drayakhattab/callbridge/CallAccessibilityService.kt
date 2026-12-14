package com.drayakhattab.callbridge

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class CallAccessibilityService : AccessibilityService() {

    private val timerRegex = Regex("^\\d{1,2}:\\d{2}(:\\d{2})?$")

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (CallBridgeService.activeCommand == null || !CallBridgeService.wasOffhook) return
        if (CallBridgeService.isCallAnsweredLive) return

        val root = rootInActiveWindow ?: return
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
    }

    private fun containsActiveCallTimer(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        val txt = node.text?.toString()?.trim() ?: ""
        if (txt.isNotEmpty() && timerRegex.matches(txt)) {
            return true
        }
        for (i in 0 until node.childCount) {
            if (containsActiveCallTimer(node.getChild(i))) {
                return true
            }
        }
        return false
    }

    override fun onInterrupt() {}
}
