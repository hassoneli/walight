package com.netcompss.walight.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.netcompss.walight.MainActivity
import com.netcompss.walight.R
import com.netcompss.walight.model.NewMessageEvent
import com.netcompss.walight.model.WaCallDirection
import com.netcompss.walight.model.WaCallPhase
import com.netcompss.walight.model.WaCallState

object WaNotificationHelper {

    const val CHANNEL_SERVICE = "walight_monitor_service"
    const val CHANNEL_MESSAGES = "walight_incoming_messages"
    const val CHANNEL_CALLS = "walight_voice_calls"
    const val FOREGROUND_NOTIFICATION_ID = 1001
    const val CALL_NOTIFICATION_ID = 1002

    const val KEY_TEXT_REPLY = "key_walight_text_reply"
    const val EXTRA_CHAT_ID = "extra_chat_id"
    const val EXTRA_CHAT_NAME = "extra_chat_name"
    const val EXTRA_NOTIFICATION_ID = "extra_notification_id"

    private val QUICK_REPLY_CHOICES = arrayOf(
        "OK 👍",
        "On my way",
        "Call you later",
        "Yes",
        "No"
    )

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val serviceChannel = NotificationChannel(
            CHANNEL_SERVICE,
            context.getString(R.string.channel_service_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.channel_service_desc)
            setShowBadge(false)
        }

        val messageChannel = NotificationChannel(
            CHANNEL_MESSAGES,
            context.getString(R.string.channel_messages_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.channel_messages_desc)
            enableVibration(true)
        }

        val callsChannel = NotificationChannel(
            CHANNEL_CALLS,
            context.getString(R.string.channel_calls_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.channel_calls_desc)
            enableVibration(true)
            setShowBadge(false)
        }

        manager.createNotificationChannel(serviceChannel)
        manager.createNotificationChannel(messageChannel)
        manager.createNotificationChannel(callsChannel)
    }

    fun buildForegroundNotification(context: Context, statusText: String): Notification {
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(statusText)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(contentPendingIntent)
            .build()
    }

    fun showIncomingMessageNotification(context: Context, event: NewMessageEvent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val notificationId = 2000 + (event.chatId.hashCode() and 0x7FFF)

        val openChatIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_CHAT_ID, event.chatId)
            putExtra(EXTRA_CHAT_NAME, event.chatName)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            openChatIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val remoteInput = RemoteInput.Builder(KEY_TEXT_REPLY)
            .setLabel(context.getString(R.string.reply_hint))
            .setChoices(QUICK_REPLY_CHOICES)
            .build()

        val replyIntent = Intent(context, NotificationReplyReceiver::class.java).apply {
            putExtra(EXTRA_CHAT_ID, event.chatId)
            putExtra(EXTRA_CHAT_NAME, event.chatName)
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }
        val replyPendingIntent = PendingIntent.getBroadcast(
            context,
            notificationId,
            replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )

        val replyAction = NotificationCompat.Action.Builder(
            R.drawable.ic_notification,
            context.getString(R.string.reply_action),
            replyPendingIntent
        )
            .addRemoteInput(remoteInput)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .build()

        val senderPerson = Person.Builder()
            .setName(event.chatName)
            .build()

        val messagingStyle = NotificationCompat.MessagingStyle(
            Person.Builder().setName("You").build()
        )
            .setConversationTitle(event.chatName)
            .addMessage(event.messagePreview, System.currentTimeMillis(), senderPerson)

        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_notification)
            .setStyle(messagingStyle)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .addAction(replyAction)
            .extend(
                NotificationCompat.WearableExtender()
                    .addAction(replyAction)
            )
            .build()

        NotificationManagerCompat.from(context).notify(notificationId, notification)
    }

    fun buildCallNotification(context: Context, state: WaCallState): Notification {
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            CALL_NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val peerTitle = state.peerName.ifBlank { state.peerJid.ifBlank { "WhatsApp Call" } }
        val statusText = when (state.phase) {
            WaCallPhase.RINGING -> if (state.direction == WaCallDirection.INCOMING) "Incoming voice call" else "Ringing…"
            WaCallPhase.CALLING -> "Calling…"
            WaCallPhase.CONNECTING -> "Connecting…"
            WaCallPhase.ACTIVE -> if (state.isMuted) "On call (muted)" else "On call"
            WaCallPhase.ENDED -> "Call ended"
            WaCallPhase.IDLE -> "WhatsApp Call"
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_CALLS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(peerTitle)
            .setContentText(statusText)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setContentIntent(contentPendingIntent)

        if (state.phase == WaCallPhase.RINGING && state.direction == WaCallDirection.INCOMING) {
            builder.setFullScreenIntent(contentPendingIntent, true)

            val answerIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NEW_TASK
                action = WaCallService.ACTION_ANSWER
            }
            val answerPi = PendingIntent.getActivity(
                context,
                CALL_NOTIFICATION_ID + 1,
                answerIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val rejectIntent = Intent(context, WaCallService::class.java).apply {
                action = WaCallService.ACTION_REJECT
            }
            val rejectPi = PendingIntent.getService(
                context,
                CALL_NOTIFICATION_ID + 2,
                rejectIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            builder.addAction(R.drawable.ic_notification, "Answer", answerPi)
            builder.addAction(R.drawable.ic_notification, "Decline", rejectPi)
        } else {
            val hangupIntent = Intent(context, WaCallService::class.java).apply {
                action = WaCallService.ACTION_HANGUP
            }
            val hangupPi = PendingIntent.getService(
                context,
                CALL_NOTIFICATION_ID + 3,
                hangupIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(R.drawable.ic_notification, "End Call", hangupPi)
        }

        return builder.build()
    }

    fun cancelNotification(context: Context, notificationId: Int) {
        NotificationManagerCompat.from(context).cancel(notificationId)
    }
}
