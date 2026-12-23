package com.example.kineto.nfc

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.cardemulation.CardEmulation
import android.os.Bundle
import android.util.Log
import java.util.concurrent.Executors

/**
 * Sender side of the NFC tap handshake while Kineto is open.
 *
 * NFC only carries the tap intro: a tiny JSON beacon with the receiver's advertised name
 * and, when Wi-Fi or hotspot is active, its local address. After the tap, the files move
 * over the local network. Reader mode is only available to the foreground activity; the
 * tap that happens inside another app is handled by [TapShareActivity] through tag
 * dispatch. Both use [TapBeaconReader] for the actual APDU exchange.
 */
object NfcTapHandshakeManager {

    private const val TAG = "NfcTap"

    /** Kept for the manifest/AID documentation and older call sites. */
    const val AID = TapBeaconReader.AID

    private val executor = Executors.newSingleThreadExecutor()

    /** True while this app's foreground reader mode owns NFC taps. */
    @Volatile
    var readerActive: Boolean = false
        private set

    /** True while MainActivity is started, so tag dispatch cannot auto-send over it. */
    @Volatile
    private var mainVisible: Boolean = false

    fun setMainVisible(visible: Boolean) {
        mainVisible = visible
    }

    fun isMainVisible(): Boolean = mainVisible

    fun isAvailable(context: Context): Boolean = NfcAdapter.getDefaultAdapter(context) != null

    fun isEnabled(context: Context): Boolean =
        NfcAdapter.getDefaultAdapter(context)?.isEnabled == true

    /**
     * Starts reader mode. [onOffer] receives the peer's handshake, [onNothing] fires
     * when a tag is touched but it is not a Kineto phone, and [onFailed] fires only
     * after every retry attempt fails.
     */
    fun startReader(
        activity: Activity,
        localOfferProvider: () -> String? = { null },
        onOffer: (TapOffer) -> Unit,
        onNothing: () -> Unit,
        onFailed: (String) -> Unit
    ): Boolean {
        val adapter = NfcAdapter.getDefaultAdapter(activity) ?: return false
        if (!adapter.isEnabled) return false

        val callback = NfcAdapter.ReaderCallback { tag: Tag ->
            executor.execute {
                val localOffer = runCatching { localOfferProvider() }.getOrNull()
                when (val result = TapBeaconReader.read(tag, localOffer)) {
                    is TapReadResult.Ok -> activity.runOnUiThread { onOffer(result.offer) }
                    is TapReadResult.Failed -> activity.runOnUiThread { onFailed(result.message) }
                    TapReadResult.NotKineto -> activity.runOnUiThread { onNothing() }
                }
            }
        }

        // No platform tap sound while Kineto is in front: the NFC handshake uses only
        // the silent Portal Warp haptics. Reader mode also takes priority over the
        // manifest TECH_DISCOVERED dispatch (TapShareActivity), so that activity cannot
        // steal the tap while this reader is active. Hold the tag a little longer so
        // the HCE-to-reader role switch settles.
        // NOTE: when Kineto is not in front, Android's tag-dispatch sound for
        // TECH_DISCOVERED is system-controlled and cannot be muted by the app.
        val extras = Bundle().apply {
            putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 500)
        }
        val started = runCatching {
            adapter.enableReaderMode(
                activity,
                callback,
                NfcAdapter.FLAG_READER_NFC_A or
                    NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK or
                    NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS,
                extras
            )
        }.onFailure { Log.w(TAG, "Could not start reader mode", it) }.isSuccess
        if (started) readerActive = true
        return started
    }

    fun stopReader(activity: Activity) {
        readerActive = false
        runCatching { NfcAdapter.getDefaultAdapter(activity)?.disableReaderMode(activity) }
    }

    /**
     * Makes Kineto's HCE service the preferred one while the tap UI is in front, so
     * wallet apps do not take the tap first.
     */
    fun setPreferredService(activity: Activity) {
        val adapter = NfcAdapter.getDefaultAdapter(activity) ?: return
        runCatching {
            CardEmulation.getInstance(adapter).setPreferredService(
                activity,
                ComponentName(activity, NfcTapHostApduService::class.java)
            )
        }.onFailure { Log.w(TAG, "Could not set preferred HCE service", it) }
    }

    fun clearPreferredService(activity: Activity) {
        val adapter = NfcAdapter.getDefaultAdapter(activity) ?: return
        runCatching {
            CardEmulation.getInstance(adapter).unsetPreferredService(activity)
        }.onFailure { Log.w(TAG, "Could not clear preferred HCE service", it) }
    }
}
