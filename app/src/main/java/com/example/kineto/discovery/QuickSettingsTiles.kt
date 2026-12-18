package com.example.kineto.discovery

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import com.example.kineto.R
import java.util.function.Consumer

/**
 * Adds both Kineto Quick Settings tiles from one button: the receiving tile for
 * phone-to-phone transfers and the server tile for PC transfers.
 */
object QuickSettingsTiles {

    fun isAddSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun requestAddBoth(context: Context) {
        if (!isAddSupported()) return
        val manager = context.getSystemService(StatusBarManager::class.java) ?: return
        val icon = Icon.createWithResource(context, R.drawable.ic_stat_kineto)
        val executor = context.mainExecutor
        val receiving = ComponentName(context, VisibilityTileService::class.java)
        val server = ComponentName(context, ServerTileService::class.java)
        runCatching {
            manager.requestAddTileService(
                receiving,
                "Kineto receiving",
                icon,
                executor,
                Consumer<Int> {
                    // Ask for the second tile after the first request is handled.
                    runCatching {
                        manager.requestAddTileService(
                            server,
                            "Kineto server",
                            icon,
                            executor,
                            Consumer<Int> { }
                        )
                    }
                }
            )
        }
    }
}
