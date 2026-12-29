package com.example.kineto.transfer

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.example.kineto.nearby.NearbyTransferManager
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.prefs.resolveDarkTheme
import com.example.kineto.ui.theme.KinetoTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Draws the transfer animation above whatever app is on screen, using the overlay
 * permission ("Animate over other apps"). It only exists while a transfer is running and
 * only starts when the permission has been granted, so phones without it keep the
 * in-app animation and the notification.
 */
class OverlayHudService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watchJob: Job? = null
    private var windowManager: WindowManager? = null
    private var hudView: ComposeView? = null

    private val lifecycleOwner = HudLifecycleOwner()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        lifecycleOwner.restoreSavedState()
        lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        showHud()
        watchJob = scope.launch {
            NearbyTransferManager.session.collect { session ->
                if (session == null) stopSelf()
            }
        }
    }

    override fun onDestroy() {
        watchJob?.cancel()
        scope.cancel()
        hudView?.let { view ->
            runCatching { windowManager?.removeView(view) }
            hudView = null
        }
        lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }

    /** Removes the overlay window at once and stops the service. */
    private fun closeOverlay() {
        hudView?.let { view ->
            runCatching { windowManager?.removeView(view) }
            hudView = null
        }
        stopSelf()
    }

    private fun showHud() {
        val manager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeViewModelStoreOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            setContent {
                val themeMode by AppPreferences.themeMode.collectAsState()
                KinetoTheme(darkTheme = resolveDarkTheme(themeMode, isSystemInDarkTheme())) {
                    DirectionalTransferOverlay(
                        modifier = Modifier.fillMaxSize(),
                        onPortalFinished = { closeOverlay() }
                    )
                }
            }
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        try {
            manager.addView(view, params)
            windowManager = manager
            hudView = view
        } catch (e: Exception) {
            Log.w("OverlayHud", "Could not attach overlay", e)
            stopSelf()
        }
    }

    companion object {
        private const val TAG = "OverlayHud"

        /** Starts the overlay when the user granted "Display over other apps". */
        fun showIfAllowed(context: Context) {
            val app = context.applicationContext
            if (!Settings.canDrawOverlays(app)) return
            runCatching {
                app.startService(Intent(app, OverlayHudService::class.java))
            }.onFailure { Log.w(TAG, "Could not start overlay", it) }
        }

        fun dismiss(context: Context?) {
            val app = context?.applicationContext ?: return
            runCatching { app.stopService(Intent(app, OverlayHudService::class.java)) }
        }
    }
}

private class HudLifecycleOwner : LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {
    val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
    override val viewModelStore = ViewModelStore()

    private val savedStateController = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    fun restoreSavedState() = savedStateController.performRestore(null)
}
