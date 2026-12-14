package com.example.kineto.prefs

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.example.kineto.network.LanPeer
import com.example.kineto.transfer.TransferFlowDirection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

    /**
     * Persisted user settings, backed by SharedPreferences and exposed as StateFlows
     * so the UI reacts without polling.
     *
     * The phone-to-phone path is Wi-Fi-first when the phones are reachable over Wi-Fi,
     * with Nearby Connections as the fallback. NFC is only the tap intro.
     */
    object AppPreferences {

    private const val FILE_NAME = "kineto_prefs"
    private const val KEY_AUTO_START = "auto_start_server"
    private const val KEY_USB_ONLY = "usb_only_server"
    private const val KEY_REDUCE_MOTION = "reduce_motion"
    private const val KEY_KEEP_AFTER_DOWNLOAD = "keep_after_download"
    private const val KEY_NEARBY_AUTO_ACCEPT = "nearby_auto_accept"
    private const val KEY_FLOW_DIRECTION = "flow_direction"
    private const val KEY_OVERLAY_ANIMATION = "overlay_animation"
    private const val KEY_DISPLAY_NAME = "display_name"
    private const val KEY_TRUSTED_PEERS = "trusted_peers"
    private const val KEY_AUTO_HIDE_VISIBLE = "auto_hide_visible"
    private const val KEY_SKIP_IDENTICAL = "skip_identical"
    private const val KEY_USB_ONLY_CHOSEN = "usb_only_chosen"
    private const val KEY_FORCE_DARK = "force_dark"
    private const val KEY_RECENT_PEERS = "recent_peers"
    private const val KEY_SAVE_TREE = "save_tree"
    private const val KEY_USE_HTTPS = "use_https"
    private const val KEY_CERT_FINGERPRINT = "cert_fingerprint"
    private const val KEY_CLIPBOARD_HANDOFF = "clipboard_handoff"

    /** How long an accepted phone keeps skipping the confirmation prompt. */
    private const val TRUST_RETENTION_MS = 30L * 24 * 60 * 60 * 1000

    /** A phone that was accepted before, so its next send needs no code check. */
    private class TrustedPeer(val name: String, val at: Long)

    /** Server starts by default so the PC can connect without an extra tap. */
    private val _autoStartServer = MutableStateFlow(true)
    val autoStartServer: StateFlow<Boolean> = _autoStartServer.asStateFlow()

    /** When on, the PC server starts only while a USB data link is present. */
    private val _usbOnlyServer = MutableStateFlow(false)
    val usbOnlyServer: StateFlow<Boolean> = _usbOnlyServer.asStateFlow()

    /** When on, transfers use HTTPS on the PC link. HTTP is still served for testing. */
    private val _useHttps = MutableStateFlow(false)
    val useHttps: StateFlow<Boolean> = _useHttps.asStateFlow()

    /** SHA-256 of the current HTTPS certificate, so Settings can show it. */
    private val _certFingerprint = MutableStateFlow("")
    val certFingerprint: StateFlow<String> = _certFingerprint.asStateFlow()

    /** When on, Kineto picks up copied text each time it comes to the front. */
    private val _clipboardHandoff = MutableStateFlow(false)
    val clipboardHandoff: StateFlow<Boolean> = _clipboardHandoff.asStateFlow()

    /** When on, transitions become short cross-fades instead of full motion. */
    private val _reduceMotion = MutableStateFlow(false)
    val reduceMotion: StateFlow<Boolean> = _reduceMotion.asStateFlow()

    /** When on, a downloaded file stays in the queue instead of being removed. */
    private val _keepAfterDownload = MutableStateFlow(false)
    val keepAfterDownload: StateFlow<Boolean> = _keepAfterDownload.asStateFlow()

    /** When on, incoming phone-to-phone transfers are accepted without a prompt. */
    private val _nearbyAutoAccept = MutableStateFlow(false)
    val nearbyAutoAccept: StateFlow<Boolean> = _nearbyAutoAccept.asStateFlow()

    /** Last direction chosen on the dial, reused by the NFC tap flow. */
    private val _flowDirection = MutableStateFlow(TransferFlowDirection.Default)
    val flowDirection: StateFlow<TransferFlowDirection> = _flowDirection.asStateFlow()

    /** When on, transfers animate on top of other apps (needs overlay permission). */
    private val _overlayAnimation = MutableStateFlow(true)
    val overlayAnimation: StateFlow<Boolean> = _overlayAnimation.asStateFlow()

    /** Name other phones see; blank means "use the phone model". */
    private val _displayName = MutableStateFlow("")
    val displayName: StateFlow<String> = _displayName.asStateFlow()

    /** Phones accepted before, newest first, so repeat sends skip the code prompt. */
    private val _trustedPeers = MutableStateFlow<List<String>>(emptyList())
    val trustedPeers: StateFlow<List<String>> = _trustedPeers.asStateFlow()

    /** When on, "Visible" switches itself off after five idle minutes. */
    private val _autoHideVisible = MutableStateFlow(true)
    val autoHideVisible: StateFlow<Boolean> = _autoHideVisible.asStateFlow()

    /** When on, an incoming file identical to one already received is not saved again. */
    private val _skipIdenticalFiles = MutableStateFlow(true)
    val skipIdenticalFiles: StateFlow<Boolean> = _skipIdenticalFiles.asStateFlow()

    /**
     * When on, the app uses the Kineto midnight navy palette whatever the phone is set
     * to. It is on by default, because the brand is dark-first. Turning it off makes the
     * app follow the phone's own light or dark setting. These are the only two choices,
     * so one switch is enough.
     */
    private val _forceDark = MutableStateFlow(true)
    val forceDark: StateFlow<Boolean> = _forceDark.asStateFlow()

    /** Phones this one sent to before, newest first, for a one-tap "Send again". */
    private val _recentPeers = MutableStateFlow<List<LanPeer>>(emptyList())
    val recentPeers: StateFlow<List<LanPeer>> = _recentPeers.asStateFlow()

    /** Folder chosen for received files; null means Downloads/Kineto. */
    private val _saveTreeUri = MutableStateFlow<String?>(null)
    val saveTreeUri: StateFlow<String?> = _saveTreeUri.asStateFlow()

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context) {
        if (loaded) return
        val prefs = prefs(context)
        _autoStartServer.value = prefs.getBoolean(KEY_AUTO_START, true)
        // Older builds shipped with this rule on, which closed the PC page over Wi-Fi.
        // Only honour it once the user has actually chosen a value.
        val usbOnlyChosen = prefs.getBoolean(KEY_USB_ONLY_CHOSEN, false)
        _usbOnlyServer.value = usbOnlyChosen && prefs.getBoolean(KEY_USB_ONLY, false)
        if (!usbOnlyChosen) prefs.edit().putBoolean(KEY_USB_ONLY, false).apply()
        _reduceMotion.value = prefs.getBoolean(KEY_REDUCE_MOTION, false)
        _keepAfterDownload.value = prefs.getBoolean(KEY_KEEP_AFTER_DOWNLOAD, false)
        _nearbyAutoAccept.value = prefs.getBoolean(KEY_NEARBY_AUTO_ACCEPT, false)
        _flowDirection.value = TransferFlowDirection.fromWire(prefs.getString(KEY_FLOW_DIRECTION, null))
        _overlayAnimation.value = prefs.getBoolean(KEY_OVERLAY_ANIMATION, true)
        _displayName.value = prefs.getString(KEY_DISPLAY_NAME, "").orEmpty()
        _trustedPeers.value = readTrusted(prefs).map { it.name }
        _autoHideVisible.value = prefs.getBoolean(KEY_AUTO_HIDE_VISIBLE, true)
        _skipIdenticalFiles.value = prefs.getBoolean(KEY_SKIP_IDENTICAL, true)
        _forceDark.value = prefs.getBoolean(KEY_FORCE_DARK, true)
        _recentPeers.value = readRecentPeers(prefs)
        _saveTreeUri.value = prefs.getString(KEY_SAVE_TREE, null)
        _useHttps.value = prefs.getBoolean(KEY_USE_HTTPS, false)
        _certFingerprint.value = prefs.getString(KEY_CERT_FINGERPRINT, "").orEmpty()
        _clipboardHandoff.value = prefs.getBoolean(KEY_CLIPBOARD_HANDOFF, false)
        loaded = true
    }

    fun setAutoStartServer(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_START, enabled).apply()
        _autoStartServer.value = enabled
        loaded = true
    }

    fun setUsbOnlyServer(context: Context, enabled: Boolean) {
        prefs(context).edit()
            .putBoolean(KEY_USB_ONLY, enabled)
            .putBoolean(KEY_USB_ONLY_CHOSEN, true)
            .apply()
        _usbOnlyServer.value = enabled
        loaded = true
    }

    fun setReduceMotion(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_REDUCE_MOTION, enabled).apply()
        _reduceMotion.value = enabled
        loaded = true
    }

    fun setKeepAfterDownload(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_KEEP_AFTER_DOWNLOAD, enabled).apply()
        _keepAfterDownload.value = enabled
        loaded = true
    }

    fun setNearbyAutoAccept(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NEARBY_AUTO_ACCEPT, enabled).apply()
        _nearbyAutoAccept.value = enabled
        loaded = true
    }

    fun setFlowDirection(context: Context, direction: TransferFlowDirection) {
        prefs(context).edit().putString(KEY_FLOW_DIRECTION, direction.wire).apply()
        _flowDirection.value = direction
        loaded = true
    }

    fun setOverlayAnimation(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_OVERLAY_ANIMATION, enabled).apply()
        _overlayAnimation.value = enabled
        loaded = true
    }

    fun setForceDark(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FORCE_DARK, enabled).apply()
        _forceDark.value = enabled
        loaded = true
    }

    fun setUseHttps(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_USE_HTTPS, enabled).apply()
        _useHttps.value = enabled
        loaded = true
    }

    fun setClipboardHandoff(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CLIPBOARD_HANDOFF, enabled).apply()
        _clipboardHandoff.value = enabled
        loaded = true
    }

    /** Saves the fingerprint of the certificate the server now uses. */
    fun setCertFingerprint(context: Context, fingerprint: String) {
        loaded = true
        if (_certFingerprint.value == fingerprint) return
        prefs(context).edit().putString(KEY_CERT_FINGERPRINT, fingerprint).apply()
        _certFingerprint.value = fingerprint
    }

    /** Remembers a phone that just received files, so the next send is one tap. */
    fun rememberPeer(context: Context, peer: LanPeer) {
        if (peer.host.isBlank()) return
        val prefs = prefs(context)
        val list = readRecentPeers(prefs)
            .filterNot { it.host == peer.host && it.port == peer.port }
            .toMutableList()
        list.add(0, peer)
        val kept = list.take(6)
        writeRecentPeers(prefs, kept)
        _recentPeers.value = kept
        loaded = true
    }

    fun forgetRecentPeers(context: Context) {
        prefs(context).edit().remove(KEY_RECENT_PEERS).apply()
        _recentPeers.value = emptyList()
    }

    /** Stores the folder picked for received files; null restores the default. */
    fun setSaveTree(context: Context, uri: Uri?) {
        val prefs = prefs(context)
        if (uri == null) {
            prefs.edit().remove(KEY_SAVE_TREE).apply()
            _saveTreeUri.value = null
        } else {
            prefs.edit().putString(KEY_SAVE_TREE, uri.toString()).apply()
            _saveTreeUri.value = uri.toString()
        }
        loaded = true
    }

    /** Synchronous read for the receive path. */
    fun saveTree(context: Context): Uri? {
        ensureLoaded(context)
        return _saveTreeUri.value?.let { Uri.parse(it) }
    }

    fun setSkipIdenticalFiles(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SKIP_IDENTICAL, enabled).apply()
        _skipIdenticalFiles.value = enabled
        loaded = true
    }

    fun setAutoHideVisible(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_HIDE_VISIBLE, enabled).apply()
        _autoHideVisible.value = enabled
        loaded = true
    }

    fun setDisplayName(context: Context, name: String) {
        val trimmed = name.trim().take(24)
        prefs(context).edit().putString(KEY_DISPLAY_NAME, trimmed).apply()
        _displayName.value = trimmed
        loaded = true
    }

    /**
     * Remembers a phone we accepted a transfer from. Stored as a timestamped list so
     * the entry can expire: a code prompt every 30 days is a reasonable re-check.
     */
    fun trustPeer(context: Context, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val prefs = prefs(context)
        val now = System.currentTimeMillis()
        val peers = readTrusted(prefs)
            .filterNot { it.name.equals(trimmed, ignoreCase = true) }
            .toMutableList()
        peers.add(0, TrustedPeer(trimmed, now))
        // Keep the list small; old peers are prompt-only, not lost functionality.
        val trimmedList = peers.take(20)
        writeTrusted(prefs, trimmedList)
        _trustedPeers.value = trimmedList.map { it.name }
        loaded = true
    }

    /** True when this peer was accepted within the retention window. */
    fun isTrustedPeer(context: Context, name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        val now = System.currentTimeMillis()
        return readTrusted(prefs(context)).any {
            it.name.equals(trimmed, ignoreCase = true) && now - it.at < TRUST_RETENTION_MS
        }
    }

    fun forgetTrustedPeers(context: Context) {
        prefs(context).edit().remove(KEY_TRUSTED_PEERS).apply()
        _trustedPeers.value = emptyList()
    }

    /** Synchronous read, safe to call from the server thread. */
    fun keepAfterDownload(context: Context): Boolean {
        ensureLoaded(context)
        return _keepAfterDownload.value
    }

    /** Synchronous read used by the advertising path. */
    fun displayName(context: Context): String {
        ensureLoaded(context)
        return _displayName.value
    }

    fun useHttps(context: Context): Boolean {
        ensureLoaded(context)
        return _useHttps.value
    }

    private fun readRecentPeers(prefs: SharedPreferences): List<LanPeer> {
        val raw = prefs.getString(KEY_RECENT_PEERS, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                val host = obj.optString("host").takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                LanPeer(
                    id = obj.optString("id", host),
                    name = obj.optString("name", "Kineto phone"),
                    host = host,
                    port = obj.optInt("port", 8080)
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun writeRecentPeers(prefs: SharedPreferences, peers: List<LanPeer>) {
        val array = JSONArray()
        peers.forEach { peer ->
            array.put(
                JSONObject()
                    .put("id", peer.id)
                    .put("name", peer.name)
                    .put("host", peer.host)
                    .put("port", peer.port)
            )
        }
        prefs.edit().putString(KEY_RECENT_PEERS, array.toString()).apply()
    }

    private fun readTrusted(prefs: SharedPreferences): List<TrustedPeer> {
        val raw = prefs.getString(KEY_TRUSTED_PEERS, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            val now = System.currentTimeMillis()
            (0 until array.length()).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                val name = obj.optString("name").takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val at = obj.optLong("at", 0L)
                if (now - at >= TRUST_RETENTION_MS) null else TrustedPeer(name, at)
            }.sortedByDescending { it.at }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun writeTrusted(prefs: SharedPreferences, peers: List<TrustedPeer>) {
        val array = JSONArray()
        peers.forEach { peer ->
            array.put(JSONObject().put("name", peer.name).put("at", peer.at))
        }
        prefs.edit().putString(KEY_TRUSTED_PEERS, array.toString()).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
}
