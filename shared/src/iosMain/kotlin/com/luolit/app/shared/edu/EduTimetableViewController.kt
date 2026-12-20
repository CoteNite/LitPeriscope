@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)

package com.luolit.app.shared.edu

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.window.ComposeUIViewController
import kotlin.native.ref.WeakReference
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Network.nw_path_get_status
import platform.Network.nw_path_monitor_cancel
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.UIKit.UIModalPresentationFullScreen
import platform.UIKit.UINavigationController
import platform.UIKit.UISceneActivationStateForegroundActive
import platform.UIKit.UISceneDidActivateNotification
import platform.UIKit.UIViewController
import platform.darwin.dispatch_get_main_queue

fun eduTimetableViewController(): UIViewController {
    var host: WeakReference<UIViewController>? = null
    fun currentScene() = host?.get()?.viewIfLoaded?.window?.windowScene
    return ComposeUIViewController {
        val scope = rememberCoroutineScope()
        val transport = remember { IosSchoolTimetableTransport() }
        val controller = remember {
            EduTimetableController(
                source = SchoolTimetableService(transport),
                files = IosEduAccountFiles(),
                sessions = IosEduSessionStorage(),
                prefs = IosEduTimetablePreferences(),
                scope = scope,
            )
        }
        DisposableEffect(controller) {
            var observing = true
            var latestOnline: Boolean? = null
            val monitor = nw_path_monitor_create()
            nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
            nw_path_monitor_set_update_handler(monitor) { path ->
                if (observing) {
                    val first = latestOnline == null
                    val online = nw_path_get_status(path) == nw_path_status_satisfied
                    latestOnline = online
                    val scene = currentScene()
                    if (!online || scene?.activationState == UISceneActivationStateForegroundActive) {
                        controller.onConnectivityChanged(online)
                        if (first && online) controller.onForeground()
                    }
                }
            }
            nw_path_monitor_start(monitor)
            val notifications = NSNotificationCenter.defaultCenter
            val active = notifications.addObserverForName(
                UISceneDidActivateNotification, null, NSOperationQueue.mainQueue,
            ) { event ->
                val scene = currentScene()
                val online = latestOnline
                if (observing && scene != null && event?.`object` == scene && online != null) {
                    controller.onConnectivityChanged(online)
                    controller.onForeground()
                }
            }
            onDispose {
                observing = false
                notifications.removeObserver(active)
                nw_path_monitor_cancel(monitor)
                transport.close()
            }
        }
        EduTimetableApp(controller, onLogin = {
            val presenter = host?.get()
            if (presenter != null && presenter.presentedViewController == null) {
                val login = IosEduLoginViewController(scope, controller::completeLogin)
                val navigation = UINavigationController(rootViewController = login)
                navigation.modalPresentationStyle = UIModalPresentationFullScreen
                presenter.presentViewController(navigation, animated = true, completion = null)
            }
        })
    }.also { host = WeakReference(it) }
}
