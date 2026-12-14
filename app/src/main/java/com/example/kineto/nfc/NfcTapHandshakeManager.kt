package com.example.kineto.nfc

import android.app.Activity
import android.content.Context
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.util.Log
import java.util.concurrent.Executors

/**
 * Sender side of the NFC tap handshake while Kineto is open.
 *
 * NFC only carries the tap intro: a tiny JSON beacon with the receiver's advertised name.
 * After the tap, the files move over the phone-to-phone path the app chooses, which today
 * means Wi-Fi-first when available and Nearby as the fallback. Reader mode is only
 * available to the foreground activity; the tap that happens inside another app is handled
 * by [TapShareActivity] through tag dispatch. Both use [TapBeaconReader] for the actual
 * APDU exchange.
 */
object NfcTapHandshakeManager {

    private const val TAG = "NfcTap"

    /** Kept for the manifest/AID documentation and older call sites. */
    const val AID = TapBeaconReader.AID

    private val executor = Executors.newSingleThreadExecutor()

    fun isAvailable(context: Context): Boolean = NfcAdapter.getDefaultAdapter(context) != null

    fun isEnabled(context: Context): Boolean =
        NfcAdapter.getDefaultAdapter(context)?.isEnabled == true

    /**
     * Starts reader mode. [onName] receives the peer's advertised name, [onNothing] fires
     * when a tag is touched but it is not a Kineto phone.
     */
    fun startReader(
        activity: Activity,
        onName: (String) -> Unit,
        onNothing: () -> Unit
    ): Boolean {
        val adapter = NfcAdapter.getDefaultAdapter(activity) ?: return false
        if (!adapter.isEnabled) return false

        val callback = NfcAdapter.ReaderCallback { tag: Tag ->
            executor.execute {
                val name = TapBeaconReader.readOffer(tag)
                activity.runOnUiThread {
                    if (name.isNullOrBlank()) onNothing() else onName(name)
                }
            }
        }

        return runCatching {
            adapter.enableReaderMode(
                activity,
                callback,
                NfcAdapter.FLAG_READER_NFC_A or
                    NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK or
                    NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS,
                null
            )
        }.onFailure { Log.w(TAG, "Could not start reader mode", it) }.isSuccess
    }

    fun stopReader(activity: Activity) {
        runCatching { NfcAdapter.getDefaultAdapter(activity)?.disableReaderMode(activity) }
    }
}
