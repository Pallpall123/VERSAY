package com.nova.assistant

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * الخدمة اللي بتسمحلنا ننفذ: رجوع، هوم، قفل الشاشة، الإشعارات...
 * بتتفعّل يدوي مرة واحدة من إعدادات إمكانية الوصول.
 */
class NovaAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: NovaAccessibilityService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        NovaBus.post("خدمة التحكم اشتغلت", "")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // مش محتاجين نقرأ محتوى الشاشة
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }
}
