package com.example.notifications

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.example.R
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * Manages device FCM registration tokens for high-reliability push notifications.
 * Automatically rotates and registers tokens to Firestore, and revokes on user sign-out.
 *
 * To ensure 100% compatibility across legacy and canonical architectures, tokens are
 * synchronized to both the canonical `users/{userId}` document and the `private_users/{userId}`
 * document mirror.
 */
object FcmTokenManager {

    private const val TAG = "FcmTokenManager"
    private const val PREFS_NAME = "univers_fcm_prefs"
    private const val KEY_LAST_SYNCED_TOKEN = "last_synced_token"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var isSigningOut: Boolean = false

    fun isSigningOut(): Boolean = isSigningOut

    fun setSigningOut(signingOut: Boolean) {
        isSigningOut = signingOut
    }

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun getLastSyncedToken(context: Context): String? {
        return getPrefs(context).getString(KEY_LAST_SYNCED_TOKEN, null)
    }

    suspend fun fetchCurrentToken(): String? {
        return runCatching {
            FirebaseMessaging.getInstance().token.await()
        }.getOrNull()
    }

    /**
     * Synchronizes current FCM device token to Firestore `users` and `private_users` documents.
     */
    fun syncDeviceToken(context: Context, userId: String) {
        if (userId.isBlank()) return
        isSigningOut = false
        scope.launch {
            runCatching {
                if (isSigningOut) return@launch
                val token = FirebaseMessaging.getInstance().token.await()
                if (token.isNotBlank() && !isSigningOut) {
                    val db = FirebaseFirestore.getInstance(
                        context.applicationContext.getString(R.string.firestore_database_id)
                    )

                    // 1. Update canonical 'users' collection
                    runCatching {
                        db.collection("users")
                            .document(userId)
                            .update("fcmTokens", FieldValue.arrayUnion(token))
                            .await()
                        Log.d(TAG, "Registered FCM token to users/$userId")
                    }.onFailure { err ->
                        Log.e(TAG, "Failed saving FCM token to users/$userId: ${err.message}", err)
                    }

                    // 2. Update 'private_users' collection mirror
                    runCatching {
                        db.collection("private_users")
                            .document(userId)
                            .update("fcmTokens", FieldValue.arrayUnion(token))
                            .await()
                        Log.d(TAG, "Registered FCM token to private_users/$userId")
                    }.onFailure { err ->
                        Log.e(TAG, "Failed saving FCM token to private_users/$userId: ${err.message}", err)
                    }

                    getPrefs(context).edit().putString(KEY_LAST_SYNCED_TOKEN, token).apply()
                    Log.d(TAG, "Successfully registered FCM device token for user: $userId")
                }
            }.onFailure { err ->
                Log.e(TAG, "Failed to register FCM token for user $userId", err)
            }
        }
    }

    /**
     * Removes the device's FCM token from Firestore on logout.
     * Uses arrayRemove in Firestore. Setting deleteToken=true also clears the local FCM instance.
     * Sets isSigningOut=true to block race conditions with onNewToken/onTokenRefreshed.
     */
    suspend fun removeDeviceToken(context: Context, userId: String, deleteToken: Boolean = false) {
        if (userId.isBlank()) return
        isSigningOut = true
        runCatching {
            val lastToken = getLastSyncedToken(context)
                ?: runCatching { FirebaseMessaging.getInstance().token.await() }.getOrNull()

            if (!lastToken.isNullOrBlank()) {
                val db = FirebaseFirestore.getInstance(
                    context.applicationContext.getString(R.string.firestore_database_id)
                )

                // 1. Remove from 'users'
                runCatching {
                    db.collection("users")
                        .document(userId)
                        .update("fcmTokens", FieldValue.arrayRemove(lastToken))
                        .await()
                    Log.d(TAG, "Removed FCM token from users/$userId")
                }.onFailure { err ->
                    Log.e(TAG, "Failed removing token from users/$userId: ${err.message}", err)
                }

                // 2. Remove from 'private_users'
                runCatching {
                    db.collection("private_users")
                        .document(userId)
                        .update("fcmTokens", FieldValue.arrayRemove(lastToken))
                        .await()
                    Log.d(TAG, "Removed FCM token from private_users/$userId")
                }.onFailure { err ->
                    Log.e(TAG, "Failed removing token from private_users/$userId: ${err.message}", err)
                }
            }

            // Optional deleteToken (defaults to false to preserve token instance while revoking server registration)
            if (deleteToken) {
                runCatching {
                    FirebaseMessaging.getInstance().deleteToken().await()
                    Log.d(TAG, "Deleted local FCM registration token via FirebaseMessaging.deleteToken()")
                }.onFailure { err ->
                    Log.w(TAG, "Failed to delete local FCM token: ${err.message}")
                }
            }

            getPrefs(context).edit().remove(KEY_LAST_SYNCED_TOKEN).apply()
            Log.d(TAG, "Successfully completed FCM token removal for user: $userId")
        }.onFailure { err ->
            Log.e(TAG, "Failed to unregister FCM token for user $userId", err)
        }
    }

    /**
     * Non-suspending fallback for background or fire-and-forget contexts.
     */
    fun removeDeviceTokenAsync(context: Context, userId: String, deleteToken: Boolean = false) {
        if (userId.isBlank()) return
        isSigningOut = true
        scope.launch {
            removeDeviceToken(context, userId, deleteToken)
        }
    }

    /**
     * Called when FirebaseMessagingService receives onNewToken.
     */
    fun onTokenRefreshed(context: Context, newToken: String) {
        if (isSigningOut || newToken.isBlank()) {
            Log.d(TAG, "Suppressed onTokenRefreshed: isSigningOut=$isSigningOut, blank=${newToken.isBlank()}")
            return
        }
        scope.launch {
            runCatching {
                if (isSigningOut) return@launch
                val currentUid = Firebase.auth.currentUser?.uid
                if (!currentUid.isNullOrBlank()) {
                    val db = FirebaseFirestore.getInstance(
                        context.applicationContext.getString(R.string.firestore_database_id)
                    )

                    // 1. Update 'users'
                    runCatching {
                        db.collection("users")
                            .document(currentUid)
                            .update("fcmTokens", FieldValue.arrayUnion(newToken))
                            .await()
                        Log.d(TAG, "Updated refreshed FCM token in users/$currentUid")
                    }.onFailure { err ->
                        Log.e(TAG, "Failed saving refreshed token to users/$currentUid: ${err.message}", err)
                    }

                    // 2. Update 'private_users'
                    runCatching {
                        db.collection("private_users")
                            .document(currentUid)
                            .update("fcmTokens", FieldValue.arrayUnion(newToken))
                            .await()
                        Log.d(TAG, "Updated refreshed FCM token in private_users/$currentUid")
                    }.onFailure { err ->
                        Log.e(TAG, "Failed saving refreshed token to private_users/$currentUid: ${err.message}", err)
                    }

                    Log.d(TAG, "Updated refreshed FCM token in Firestore for: $currentUid")
                }
                getPrefs(context).edit().putString(KEY_LAST_SYNCED_TOKEN, newToken).apply()
            }.onFailure { err ->
                Log.e(TAG, "Failed to update refreshed token in Firestore", err)
            }
        }
    }
}
