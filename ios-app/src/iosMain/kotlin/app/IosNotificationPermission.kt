@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

// Whether iOS lets OrcaHandy post notifications, for Settings' Notifications row (Android's notifications.granted),
// and the way to change it: ask while iOS hasn't asked yet, otherwise OrcaHandy's page in iOS Settings, since an
// app can ask only once. (OrcaHandy on iOS.)
package dev.skye.orcahandy.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusEphemeral
import platform.UserNotifications.UNAuthorizationStatusNotDetermined
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNUserNotificationCenter
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

object IosNotificationPermission {
    private val center get() = UNUserNotificationCenter.currentNotificationCenter()
    private val grantedFlow = MutableStateFlow(false)
    private var undecided = true

    val granted: StateFlow<Boolean> = grantedFlow.asStateFlow()

    /** Reads iOS's answer again (it can change in iOS Settings while OrcaHandy is away). */
    fun refresh() {
        center.getNotificationSettingsWithCompletionHandler { settings ->
            val status = settings?.authorizationStatus
            dispatch_async(dispatch_get_main_queue()) {
                undecided = status == UNAuthorizationStatusNotDetermined
                grantedFlow.value = status == UNAuthorizationStatusAuthorized || status == UNAuthorizationStatusProvisional ||
                    status == UNAuthorizationStatusEphemeral
            }
        }
    }

    /** iOS's question (once per install), then [done] with the answer. */
    fun ask(done: (Boolean) -> Unit = {}) {
        center.requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound or UNAuthorizationOptionBadge) { yes, _ ->
            dispatch_async(dispatch_get_main_queue()) {
                undecided = false
                grantedFlow.value = yes
                done(yes)
            }
        }
    }

    /** Settings' Notifications row: iOS's question if it hasn't been asked, otherwise OrcaHandy's page in iOS Settings. */
    fun change() {
        if (undecided) {
            ask()
        } else {
            NSURL.URLWithString(UIApplicationOpenSettingsURLString)?.let { UIApplication.sharedApplication.openURL(it, emptyMap<Any?, Any>(), null) }
        }
    }
}
