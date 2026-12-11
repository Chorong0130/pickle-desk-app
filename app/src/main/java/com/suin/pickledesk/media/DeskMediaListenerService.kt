package com.suin.pickledesk.media

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log

/**
 * Empty notification listener.
 *
 * The service itself does nothing with notifications. Being an enabled
 * notification listener is what grants the app the right to call
 * [android.media.session.MediaSessionManager.getActiveSessions] and read the
 * metadata of whatever music app is playing.
 */
class DeskMediaListenerService : NotificationListenerService() {

    companion object {
        private const val TAG = "DeskMediaListener"

        /**
         * Notification listener access is granted by the user in system
         * settings; there is no runtime permission dialog for it.
         */
        fun isNotificationAccessGranted(context: Context): Boolean {
            val enabled = try {
                Settings.Secure.getString(
                    context.contentResolver,
                    "enabled_notification_listeners"
                )
            } catch (e: Exception) {
                Log.w(TAG, "Cannot read notification listener setting", e)
                null
            } ?: return false

            val expected = ComponentName(
                context,
                DeskMediaListenerService::class.java
            )

            return enabled
                .split(":")
                .filter { it.isNotBlank() }
                .any { entry ->
                    ComponentName.unflattenFromString(entry) == expected
                }
        }
    }
}
