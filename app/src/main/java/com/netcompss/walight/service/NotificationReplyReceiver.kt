package com.netcompss.walight.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.netcompss.walight.WaLightApplication

/**
 * Receives inline replies from Wear OS message notifications and forwards them
 * to WhatsApp via WaWebController.
 */
class NotificationReplyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val results = RemoteInput.getResultsFromIntent(intent) ?: return
        val replyText = results.getCharSequence(WaNotificationHelper.KEY_TEXT_REPLY)?.toString()?.trim()
        val chatId = intent.getStringExtra(WaNotificationHelper.EXTRA_CHAT_ID)
            ?: intent.getStringExtra(WaNotificationHelper.EXTRA_CHAT_NAME)
        val notificationId = intent.getIntExtra(WaNotificationHelper.EXTRA_NOTIFICATION_ID, -1)

        if (!replyText.isNullOrEmpty() && !chatId.isNullOrEmpty()) {
            val app = context.applicationContext as? WaLightApplication ?: return
            app.waController.ensureStarted()
            app.waController.sendMessage(chatId, replyText)
        }

        if (notificationId != -1) {
            WaNotificationHelper.cancelNotification(context, notificationId)
        }
    }
}
