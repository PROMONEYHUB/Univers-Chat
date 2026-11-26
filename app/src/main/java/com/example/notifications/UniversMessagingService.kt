package com.example.notifications

import android.content.Intent
import android.util.Log
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.example.data.model.Conversation
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class UniversMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "Refreshed FCM device token: $token")
        FcmTokenManager.onTokenRefreshed(applicationContext, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val data = message.data
        if (data.isEmpty()) {
            val notif = message.notification
            if (notif != null) {
                Log.d(TAG, "Received notification without custom data payload: ${notif.title}")
            }
            return
        }

        val type = data["type"] ?: "message"
        val currentUserId = Firebase.auth.currentUser?.uid

        when (type) {
            "call_incoming" -> {
                val callId = data["call_id"] ?: return
                val callerId = data["caller_id"].orEmpty()
                if (currentUserId != null && callerId == currentUserId) return

                val callerName = data["caller_name"] ?: data["caller_title"] ?: "Univers Contact"
                val callerPhoto = data["caller_photo"]
                val isVideo = data["is_video_call"]?.toBooleanStrictOrNull() ?: false
                val convId = data["conversation_id"]

                Log.d(TAG, "Incoming call push received: $callId from $callerName (video: $isVideo)")
                NotificationHelper.showIncomingCallNotification(
                    context = applicationContext,
                    callId = callId,
                    callerId = callerId,
                    callerName = callerName,
                    callerPhotoUrl = callerPhoto,
                    isVideoCall = isVideo,
                    conversationId = convId
                )
            }

            "call_ended", "call_cancelled", "call_missed" -> {
                val callId = data["call_id"] ?: return
                Log.d(TAG, "Call cancellation push received for: $callId")
                NotificationHelper.cancelCallNotification(applicationContext, callId)

                val dismissIntent = Intent(NotificationHelper.ACTION_DISMISS_INCOMING_CALL).apply {
                    putExtra(NotificationHelper.EXTRA_CALL_ID, callId)
                }
                applicationContext.sendBroadcast(dismissIntent)
                LocalBroadcastManager.getInstance(applicationContext).sendBroadcast(dismissIntent)
            }

            "message" -> {
                val convId = data["conversation_id"] ?: return
                val senderId = data["sender_id"].orEmpty()
                if (currentUserId != null && senderId.isNotBlank() && senderId == currentUserId) {
                    return
                }

                if (MessageNotificationCoordinator.isAppInForeground() &&
                    MessageNotificationCoordinator.getActiveConversationId() == convId
                ) {
                    // Chat is currently open and focused in foreground
                    return
                }

                val convTitle = data["conversation_title"] ?: data["title"] ?: "Univers Chat"
                val senderName = data["sender_name"] ?: "Member"
                val messageText = data["message_text"] ?: data["body"] ?: "New message received"
                val isGroup = data["is_group"]?.toBooleanStrictOrNull() ?: false
                val timestamp = data["timestamp"]?.toLongOrNull() ?: System.currentTimeMillis()

                val conversation = Conversation(
                    id = convId,
                    type = if (isGroup) Conversation.TYPE_GROUP else Conversation.TYPE_DIRECT,
                    title = convTitle
                )

                NotificationHelper.showIncomingMessageNotification(
                    context = applicationContext,
                    conversation = conversation,
                    conversationTitle = convTitle,
                    senderName = senderName,
                    messageText = messageText,
                    timestampMillis = timestamp
                )
            }
        }
    }

    companion object {
        private const val TAG = "UniversMessagingService"
    }
}
