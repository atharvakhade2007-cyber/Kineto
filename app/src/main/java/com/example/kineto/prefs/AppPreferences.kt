package com.example.kineto.prefs

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
import com.example.kineto.network.LanPeer
import com.example.kineto.transfer.TransferFlowDirection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.security.SecureRandom
import java.util.UUID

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
    private const val KEY_KEEP_AFTER_DOWNLOAD = "keep_after_download"
    private const val KEY_NEARBY_AUTO_ACCEPT = "nearby_auto_accept"
    private const val KEY_FLOW_DIRECTION = "flow_direction"
    private const val KEY_OVERLAY_ANIMATION = "overlay_animation"
    private const val KEY_DISPLAY_NAME = "display_name"
    private const val KEY_TRUSTED_PEERS = "trusted_peers"
    private const val KEY_AUTO_HIDE_VISIBLE = "auto_hide_visible"
    private const val KEY_SKIP_IDENTICAL = "skip_identical"
    private const val KEY_USB_ONLY_CHOSEN = "usb_only_chosen"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_RECENT_PEERS = "recent_peers"
    private const val KEY_SAVE_TREE = "save_tree"
    private const val KEY_USE_HTTPS = "use_https"
    private const val KEY_HTTP_WARNING_SEEN = "http_warning_seen"
    private const val KEY_KEYSTORE_PASSWORD = "keystore_password"
    private const val KEY_CERT_FINGERPRINT = "cert_fingerprint"
    private const val KEY_CLIPBOARD_HANDOFF = "clipboard_handoff"
    private const val KEY_TRUSTED_DEVICES = "trusted_devices"
    private const val KEY_AUTO_ORGANIZE = "auto_organize_files"
    private const val KEY_INCOGNITO = "incognito_mode"
    private const val KEY_SCRATCHPAD = "scratchpad"
    private const val KEY_SCRATCHPAD_COLLAPSED = "scratchpad_collapsed"
    private const val KEY_RECENT_PHONES_COLLAPSED = "recent_phones_collapsed"
    private const val KEY_TRUSTED_DEVICES_COLLAPSED = "trusted_devices_collapsed"
    private const val KEY_PC_PAIRING_MODE = "pc_pairing_mode"
    private const val KEY_GUEST_TTL_MINUTES = "guest_ttl_minutes"
    private const val KEY_PC_CLIPBOARD_SYNC = "pc_clipboard_sync"
    private const val KEY_IDLE_STOP_MINUTES = "idle_stop_minutes"
    private const val KEY_CERT_ROTATED_NOTICE = "cert_rotated_notice"
    private const val KEY_TRUSTED_TOKENS = "trusted_tokens"
    private const val KEY_INSTANCE_ID = "instance_id"
    private const val KEY_DISABLE_PEER_SHARE_ANIMATIONS = "disable_peer_share_animations"
    private const val KEY_LEGACY_DISABLE_ALL_ANIMATIONS = "disable_all_animations"
    private const val KEY_LEGACY_ANIMATIONS_ENABLED = "animations_enabled"

    /** Device kinds stored in the persistent trust list. */
    const val DEVICE_KIND_PHONE = "phone"
    const val DEVICE_KIND_PC = "pc"

    private val HASH_PATTERN = Regex("^[0-9a-f]{64}$")

    /** Largest scratchpad note accepted by the PC page and phone editor. */
    const val MAX_SCRATCHPAD_CHARS = 64 * 1024

    /** Where the latest scratchpad text came from. */
    const val SCRATCHPAD_SOURCE_NONE = "NONE"
    const val SCRATCHPAD_SOURCE_PHONE = "PHONE"
    const val SCRATCHPAD_SOURCE_PC = "PC"

    /** Shared text between the PC page and the phone app, with version metadata. */
    data class ScratchpadState(
        val text: String = "",
        val source: String = SCRATCHPAD_SOURCE_NONE,
        val updatedAtMillis: Long = 0L,
        val version: Long = 0L
    )

    /** How long an accepted phone keeps skipping the confirmation prompt. */
    private const val TRUST_RETENTION_MS = 30L * 24 * 60 * 60 * 1000

    /** A phone that was accepted before, so its next send needs no code check. */
    private class TrustedPeer(val name: String, val at: Long)

    /**
     * A device trusted by its persistent id: the sending phone's [LanDiscovery]
     * instanceId, or the PC browser's localStorage `kineto_client_id` (sent as
     * `X-Kineto-Client-Id`). Name-based [TrustedPeer] entries from older builds are
     * still honoured alongside this list.
     */
    data class TrustedDevice(
        val id: String,
        val name: String,
        val kind: String,
        val at: Long
    )

    /** A remembered "Trusted device" browser session: only the token hash is stored. */
    data class TrustedToken(
        val tokenHash: String,
        val clientId: String,
        val name: String,
        val expiresAt: Long,
        val clipboardSync: Boolean = true
    )

    /** Browser default pairing modes, shown as a segmented control in Settings. */
    const val PC_MODE_TRUSTED = "trusted"
    const val PC_MODE_PIN = "pin"
    const val PC_MODE_GUEST = "guest"

    /** Default short TTL for Guest / Quick Unlock access. */
    const val DEFAULT_GUEST_TTL_MINUTES = 15

    /** Default idle window before the local server stops itself. 0 turns it off. */
    const val DEFAULT_IDLE_STOP_MINUTES = 15

    /** Server starts by default so the PC can connect without an extra tap. */
    private val _autoStartServer = MutableStateFlow(true)
    val autoStartServer: StateFlow<Boolean> = _autoStartServer.asStateFlow()

    /** When on, the PC server starts only while a USB data link is present. */
    private val _usbOnlyServer = MutableStateFlow(false)
    val usbOnlyServer: StateFlow<Boolean> = _usbOnlyServer.asStateFlow()

    /** HTTP is the default PC link. HTTPS stays opt-in in Settings. */
    private val _useHttps = MutableStateFlow(DEFAULT_USE_HTTPS)
    val useHttps: StateFlow<Boolean> = _useHttps.asStateFlow()

    /** True after the first HTTP warning was dismissed, so it never shows again. */
    private val _httpWarningSeen = MutableStateFlow(false)
    val httpWarningSeen: StateFlow<Boolean> = _httpWarningSeen.asStateFlow()

    /** SHA-256 of the current HTTPS certificate, so Settings can show it. */
    private val _certFingerprint = MutableStateFlow("")
    val certFingerprint: StateFlow<String> = _certFingerprint.asStateFlow()

    /** Pairing mode a new browser tab gets: trusted, pin or guest. */
    private val _pcPairingMode = MutableStateFlow(PC_MODE_TRUSTED)
    val pcPairingMode: StateFlow<String> = _pcPairingMode.asStateFlow()

    /** Minutes a Guest / Quick Unlock session stays valid. */
    private val _guestTtlMinutes = MutableStateFlow(DEFAULT_GUEST_TTL_MINUTES)
    val guestTtlMinutes: StateFlow<Int> = _guestTtlMinutes.asStateFlow()

    /** Opt-in clipboard sync between the phone and the PC page. Off by default. */
    private val _pcClipboardSync = MutableStateFlow(false)
    val pcClipboardSync: StateFlow<Boolean> = _pcClipboardSync.asStateFlow()

    /** Minutes with no PC activity before the local server stops itself. 0 = never. */
    private val _idleStopMinutes = MutableStateFlow(DEFAULT_IDLE_STOP_MINUTES)
    val idleStopMinutes: StateFlow<Int> = _idleStopMinutes.asStateFlow()

    /** True after the HTTPS certificate was regenerated, until the user sees it. */
    private val _certRotatedNotice = MutableStateFlow(false)
    val certRotatedNotice: StateFlow<Boolean> = _certRotatedNotice.asStateFlow()

    /** When on, Kineto picks up copied text each time it comes to the front. */
    private val _clipboardHandoff = MutableStateFlow(false)
    val clipboardHandoff: StateFlow<Boolean> = _clipboardHandoff.asStateFlow()

    /**
     * Scoped switch: skips only NFC, QR and Wi-Fi/Bluetooth share animations.
     * General UI transitions stay on. Replaces the old global animation key.
     */
    private val _disablePeerShareAnimations = MutableStateFlow(false)
    val disablePeerShareAnimations: StateFlow<Boolean> = _disablePeerShareAnimations.asStateFlow()

    /** When on, a downloaded file stays in the queue instead of being removed. */
    private val _keepAfterDownload = MutableStateFlow(false)
    val keepAfterDownload: StateFlow<Boolean> = _keepAfterDownload.asStateFlow()

    /** When on, received files are sorted into subfolders of Download/Kineto. */
    private val _autoOrganizeFiles = MutableStateFlow(true)
    val autoOrganizeFiles: StateFlow<Boolean> = _autoOrganizeFiles.asStateFlow()

    /**
     * When on, files still transfer, but finished transfers are not written to recent
     * history, the shared-file queue on disk, or the thumbnail cache.
     */
    private val _incognitoMode = MutableStateFlow(false)
    val incognitoMode: StateFlow<Boolean> = _incognitoMode.asStateFlow()

    /**
     * Live text/link scratchpad shared with the PC page. It is persisted in
     * SharedPreferences only while Incognito mode is off; turning Incognito on wipes
     * the saved copy and keeps further edits in memory only.
     */
    private val _scratchpad = MutableStateFlow(ScratchpadState())
    val scratchpad: StateFlow<ScratchpadState> = _scratchpad.asStateFlow()

    /** Scratchpad card starts collapsed on the PC tab until the user opens it. */
    private val _scratchpadCollapsed = MutableStateFlow(true)
    val scratchpadCollapsed: StateFlow<Boolean> = _scratchpadCollapsed.asStateFlow()

    /** Recent phones panel on the Phone tab; open by default. */
    private val _recentPhonesCollapsed = MutableStateFlow(false)
    val recentPhonesCollapsed: StateFlow<Boolean> = _recentPhonesCollapsed.asStateFlow()

    /** Trusted devices panel in Settings; open by default. */
    private val _trustedDevicesCollapsed = MutableStateFlow(false)
    val trustedDevicesCollapsed: StateFlow<Boolean> = _trustedDevicesCollapsed.asStateFlow()

    /** Devices trusted by persistent id (phone instanceId / PC client id). */
    private val _trustedDevices = MutableStateFlow<List<TrustedDevice>>(emptyList())
    val trustedDevices: StateFlow<List<TrustedDevice>> = _trustedDevices.asStateFlow()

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
     * Three-way theme choice: follow the phone, or keep light or dark always. Defaults
     * to the phone setting.
     */
    private val _themeMode = MutableStateFlow(ThemeMode.Default)
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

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
        _keepAfterDownload.value = prefs.getBoolean(KEY_KEEP_AFTER_DOWNLOAD, false)
        _nearbyAutoAccept.value = prefs.getBoolean(KEY_NEARBY_AUTO_ACCEPT, false)
        _flowDirection.value = TransferFlowDirection.fromWire(prefs.getString(KEY_FLOW_DIRECTION, null))
        _overlayAnimation.value = prefs.getBoolean(KEY_OVERLAY_ANIMATION, true)
        _displayName.value = prefs.getString(KEY_DISPLAY_NAME, "").orEmpty()
        _trustedPeers.value = readTrusted(prefs).map { it.name }
        _autoHideVisible.value = prefs.getBoolean(KEY_AUTO_HIDE_VISIBLE, true)
        _skipIdenticalFiles.value = prefs.getBoolean(KEY_SKIP_IDENTICAL, true)
        _themeMode.value = ThemeMode.fromWire(prefs.getString(KEY_THEME_MODE, null))
        _recentPeers.value = readRecentPeers(prefs)
        _saveTreeUri.value = prefs.getString(KEY_SAVE_TREE, null)
        _useHttps.value = prefs.getBoolean(KEY_USE_HTTPS, DEFAULT_USE_HTTPS)
        _httpWarningSeen.value = prefs.getBoolean(KEY_HTTP_WARNING_SEEN, false)
        _certFingerprint.value = prefs.getString(KEY_CERT_FINGERPRINT, "").orEmpty()
        _pcPairingMode.value = prefs.getString(KEY_PC_PAIRING_MODE, PC_MODE_TRUSTED)
            ?.takeIf { it == PC_MODE_TRUSTED || it == PC_MODE_PIN || it == PC_MODE_GUEST }
            ?: PC_MODE_TRUSTED
        _guestTtlMinutes.value = prefs.getInt(
            KEY_GUEST_TTL_MINUTES,
            DEFAULT_GUEST_TTL_MINUTES
        ).coerceIn(1, 120)
        _pcClipboardSync.value = prefs.getBoolean(KEY_PC_CLIPBOARD_SYNC, false)
        _idleStopMinutes.value = prefs.getInt(
            KEY_IDLE_STOP_MINUTES,
            DEFAULT_IDLE_STOP_MINUTES
        ).coerceIn(0, 240)
        _certRotatedNotice.value = prefs.getBoolean(KEY_CERT_ROTATED_NOTICE, false)
        _clipboardHandoff.value = prefs.getBoolean(KEY_CLIPBOARD_HANDOFF, false)
        _trustedDevices.value = readTrustedDevices(prefs)
        _autoOrganizeFiles.value = prefs.getBoolean(KEY_AUTO_ORGANIZE, true)
        _scratchpadCollapsed.value = prefs.getBoolean(KEY_SCRATCHPAD_COLLAPSED, true)
        _recentPhonesCollapsed.value = prefs.getBoolean(KEY_RECENT_PHONES_COLLAPSED, false)
        _trustedDevicesCollapsed.value = prefs.getBoolean(KEY_TRUSTED_DEVICES_COLLAPSED, false)
        _incognitoMode.value = prefs.getBoolean(KEY_INCOGNITO, false)
        val legacyAnimationsOff = prefs.getBoolean(KEY_LEGACY_DISABLE_ALL_ANIMATIONS, false) ||
            !prefs.getBoolean(KEY_LEGACY_ANIMATIONS_ENABLED, true)
        val hadLegacyAnimationKey = prefs.contains(KEY_LEGACY_DISABLE_ALL_ANIMATIONS) ||
            prefs.contains(KEY_LEGACY_ANIMATIONS_ENABLED)
        _disablePeerShareAnimations.value = prefs.getBoolean(KEY_DISABLE_PEER_SHARE_ANIMATIONS, false) ||
            legacyAnimationsOff
        if (hadLegacyAnimationKey) {
            // Remove the old global key so it cannot linger.
            prefs.edit()
                .remove(KEY_LEGACY_DISABLE_ALL_ANIMATIONS)
                .remove(KEY_LEGACY_ANIMATIONS_ENABLED)
                .putBoolean(KEY_DISABLE_PEER_SHARE_ANIMATIONS, _disablePeerShareAnimations.value)
                .apply()
        }
        if (_incognitoMode.value) {
            prefs.edit().remove(KEY_SCRATCHPAD).apply()
            _scratchpad.value = ScratchpadState()
        } else {
            _scratchpad.value = readScratchpad(prefs)
        }
        loaded = true
        pruneTrustedTokens(context)
    }

    /**
     * Re-reads the persisted settings into the flows. It never writes, removes or
     * resets a preference, so Universal Refresh keeps every user choice.
     */
    @Synchronized
    fun reload(context: Context) {
        val prefs = prefs(context)
        _autoStartServer.value = prefs.getBoolean(KEY_AUTO_START, true)
        val usbOnlyChosen = prefs.getBoolean(KEY_USB_ONLY_CHOSEN, false)
        _usbOnlyServer.value = usbOnlyChosen && prefs.getBoolean(KEY_USB_ONLY, false)
        _keepAfterDownload.value = prefs.getBoolean(KEY_KEEP_AFTER_DOWNLOAD, false)
        _nearbyAutoAccept.value = prefs.getBoolean(KEY_NEARBY_AUTO_ACCEPT, false)
        _flowDirection.value = TransferFlowDirection.fromWire(prefs.getString(KEY_FLOW_DIRECTION, null))
        _overlayAnimation.value = prefs.getBoolean(KEY_OVERLAY_ANIMATION, true)
        _displayName.value = prefs.getString(KEY_DISPLAY_NAME, "").orEmpty()
        _trustedPeers.value = readTrusted(prefs).map { it.name }
        _autoHideVisible.value = prefs.getBoolean(KEY_AUTO_HIDE_VISIBLE, true)
        _skipIdenticalFiles.value = prefs.getBoolean(KEY_SKIP_IDENTICAL, true)
        _themeMode.value = ThemeMode.fromWire(prefs.getString(KEY_THEME_MODE, null))
        _recentPeers.value = readRecentPeers(prefs)
        _saveTreeUri.value = prefs.getString(KEY_SAVE_TREE, null)
        _useHttps.value = prefs.getBoolean(KEY_USE_HTTPS, DEFAULT_USE_HTTPS)
        _httpWarningSeen.value = prefs.getBoolean(KEY_HTTP_WARNING_SEEN, false)
        _certFingerprint.value = prefs.getString(KEY_CERT_FINGERPRINT, "").orEmpty()
        _pcPairingMode.value = prefs.getString(KEY_PC_PAIRING_MODE, PC_MODE_TRUSTED)
            ?.takeIf { it == PC_MODE_TRUSTED || it == PC_MODE_PIN || it == PC_MODE_GUEST }
            ?: PC_MODE_TRUSTED
        _guestTtlMinutes.value = prefs.getInt(
            KEY_GUEST_TTL_MINUTES,
            DEFAULT_GUEST_TTL_MINUTES
        ).coerceIn(1, 120)
        _pcClipboardSync.value = prefs.getBoolean(KEY_PC_CLIPBOARD_SYNC, false)
        _idleStopMinutes.value = prefs.getInt(
            KEY_IDLE_STOP_MINUTES,
            DEFAULT_IDLE_STOP_MINUTES
        ).coerceIn(0, 240)
        _certRotatedNotice.value = prefs.getBoolean(KEY_CERT_ROTATED_NOTICE, false)
        _clipboardHandoff.value = prefs.getBoolean(KEY_CLIPBOARD_HANDOFF, false)
        _trustedDevices.value = readTrustedDevices(prefs)
        _autoOrganizeFiles.value = prefs.getBoolean(KEY_AUTO_ORGANIZE, true)
        _scratchpadCollapsed.value = prefs.getBoolean(KEY_SCRATCHPAD_COLLAPSED, true)
        _recentPhonesCollapsed.value = prefs.getBoolean(KEY_RECENT_PHONES_COLLAPSED, false)
        _trustedDevicesCollapsed.value = prefs.getBoolean(KEY_TRUSTED_DEVICES_COLLAPSED, false)
        _incognitoMode.value = prefs.getBoolean(KEY_INCOGNITO, false)
        val legacyAnimationsOff = prefs.getBoolean(KEY_LEGACY_DISABLE_ALL_ANIMATIONS, false) ||
            !prefs.getBoolean(KEY_LEGACY_ANIMATIONS_ENABLED, true)
        _disablePeerShareAnimations.value =
            prefs.getBoolean(KEY_DISABLE_PEER_SHARE_ANIMATIONS, false) || legacyAnimationsOff
        _scratchpad.value = if (_incognitoMode.value) ScratchpadState() else readScratchpad(prefs)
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

    fun setDisablePeerShareAnimations(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DISABLE_PEER_SHARE_ANIMATIONS, enabled).apply()
        _disablePeerShareAnimations.value = enabled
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

    fun setThemeMode(context: Context, mode: ThemeMode) {
        prefs(context).edit().putString(KEY_THEME_MODE, mode.wire).apply()
        _themeMode.value = mode
        loaded = true
    }

    /** Synchronous read for the UI. */
    fun themeModeFor(context: Context): ThemeMode {
        ensureLoaded(context)
        return _themeMode.value
    }

    fun setUseHttps(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_USE_HTTPS, enabled).apply()
        _useHttps.value = enabled
        loaded = true
    }

    /** Marks the one-time HTTP warning as seen so it never appears again. */
    fun setHttpWarningSeen(context: Context) {
        prefs(context).edit().putBoolean(KEY_HTTP_WARNING_SEEN, true).apply()
        _httpWarningSeen.value = true
        loaded = true
    }

    /** Synchronous read for the UI warning gate. */
    fun httpWarningSeen(context: Context): Boolean {
        ensureLoaded(context)
        return _httpWarningSeen.value
    }

    /** Synchronous HTTPS read for the server threads. */
    fun useHttpsFor(context: Context): Boolean {
        ensureLoaded(context)
        return _useHttps.value
    }

    fun setClipboardHandoff(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CLIPBOARD_HANDOFF, enabled).apply()
        _clipboardHandoff.value = enabled
        loaded = true
    }

    fun setPcPairingMode(context: Context, mode: String) {
        val clean = if (mode == PC_MODE_PIN || mode == PC_MODE_GUEST) mode else PC_MODE_TRUSTED
        prefs(context).edit().putString(KEY_PC_PAIRING_MODE, clean).apply()
        _pcPairingMode.value = clean
        loaded = true
    }

    fun setGuestTtlMinutes(context: Context, minutes: Int) {
        val clean = minutes.coerceIn(1, 120)
        prefs(context).edit().putInt(KEY_GUEST_TTL_MINUTES, clean).apply()
        _guestTtlMinutes.value = clean
        loaded = true
    }

    fun setPcClipboardSync(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_PC_CLIPBOARD_SYNC, enabled).apply()
        _pcClipboardSync.value = enabled
        loaded = true
    }

    fun setIdleStopMinutes(context: Context, minutes: Int) {
        val clean = minutes.coerceIn(0, 240)
        prefs(context).edit().putInt(KEY_IDLE_STOP_MINUTES, clean).apply()
        _idleStopMinutes.value = clean
        loaded = true
    }

    fun setCertRotatedNotice(context: Context, show: Boolean) {
        prefs(context).edit().putBoolean(KEY_CERT_ROTATED_NOTICE, show).apply()
        _certRotatedNotice.value = show
        loaded = true
    }

    /** Synchronous reads, safe to call from the server threads. */
    fun pcPairingModeFor(context: Context): String {
        ensureLoaded(context)
        return _pcPairingMode.value
    }

    fun guestTtlMinutesFor(context: Context): Int {
        ensureLoaded(context)
        return _guestTtlMinutes.value
    }

    fun pcClipboardSyncEnabled(context: Context): Boolean {
        ensureLoaded(context)
        return _pcClipboardSync.value
    }

    fun idleStopMinutesFor(context: Context): Int {
        ensureLoaded(context)
        return _idleStopMinutes.value
    }

    fun setAutoOrganizeFiles(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_ORGANIZE, enabled).apply()
        _autoOrganizeFiles.value = enabled
        loaded = true
    }

    /** Synchronous read for the receive path. */
    fun autoOrganizeFiles(context: Context): Boolean {
        ensureLoaded(context)
        return _autoOrganizeFiles.value
    }

    fun setIncognitoMode(context: Context, enabled: Boolean) {
        ensureLoaded(context)
        val changed = _incognitoMode.value != enabled
        prefs(context).edit().putBoolean(KEY_INCOGNITO, enabled).apply()
        _incognitoMode.value = enabled
        loaded = true
        if (changed) {
            // Entering incognito wipes the persisted scratchpad; leaving it discards the
            // in-memory incognito notes too, so hidden text never reaches the disk later.
            val previous = _scratchpad.value
            _scratchpad.value = ScratchpadState(version = previous.version + 1)
            prefs(context).edit().remove(KEY_SCRATCHPAD).apply()
        }
    }

    /** Updates the shared scratchpad from the phone UI or the PC page. */
    @Synchronized
    fun updateScratchpad(context: Context, rawText: String, source: String): ScratchpadState {
        ensureLoaded(context)
        val value = rawText.take(MAX_SCRATCHPAD_CHARS)
        if (value.isEmpty()) return clearScratchpad(context)
        val cleanSource = if (source == SCRATCHPAD_SOURCE_PC) {
            SCRATCHPAD_SOURCE_PC
        } else {
            SCRATCHPAD_SOURCE_PHONE
        }
        val previous = _scratchpad.value
        if (previous.text == value && previous.source == cleanSource) return previous
        val next = ScratchpadState(
            text = value,
            source = cleanSource,
            updatedAtMillis = System.currentTimeMillis(),
            version = previous.version + 1
        )
        _scratchpad.value = next
        if (!_incognitoMode.value) persistScratchpad(context, next)
        return next
    }

    /** Empties the scratchpad on both sides and removes its saved copy. */
    @Synchronized
    fun clearScratchpad(context: Context): ScratchpadState {
        ensureLoaded(context)
        val previous = _scratchpad.value
        val next = ScratchpadState(version = previous.version + 1)
        _scratchpad.value = next
        prefs(context).edit().remove(KEY_SCRATCHPAD).apply()
        return next
    }

    private fun readScratchpad(prefs: SharedPreferences): ScratchpadState {
        val raw = prefs.getString(KEY_SCRATCHPAD, null) ?: return ScratchpadState()
        return try {
            val obj = JSONObject(raw)
            val text = obj.optString("text").take(MAX_SCRATCHPAD_CHARS)
            if (text.isEmpty()) {
                ScratchpadState()
            } else {
                val source = obj.optString("source").takeIf {
                    it == SCRATCHPAD_SOURCE_PC || it == SCRATCHPAD_SOURCE_PHONE
                } ?: SCRATCHPAD_SOURCE_NONE
                ScratchpadState(
                    text = text,
                    source = source,
                    updatedAtMillis = obj.optLong("at", 0L),
                    version = obj.optLong("version", 1L)
                )
            }
        } catch (e: JSONException) {
            ScratchpadState()
        }
    }

    private fun persistScratchpad(context: Context, state: ScratchpadState) {
        if (_incognitoMode.value) return
        val json = JSONObject()
            .put("text", state.text)
            .put("source", state.source)
            .put("at", state.updatedAtMillis)
            .put("version", state.version)
            .toString()
        prefs(context).edit().putString(KEY_SCRATCHPAD, json).apply()
    }

    /** Synchronous read for the transfer paths. */
    fun isIncognito(context: Context): Boolean {
        ensureLoaded(context)
        return _incognitoMode.value
    }

    /** Saves the fingerprint of the certificate the server now uses. */
    fun setCertFingerprint(context: Context, fingerprint: String) {
        loaded = true
        if (_certFingerprint.value == fingerprint) return
        prefs(context).edit().putString(KEY_CERT_FINGERPRINT, fingerprint).apply()
        _certFingerprint.value = fingerprint
    }

    @Volatile
    private var cachedInstanceId: String? = null

    /**
     * Persistent id for this phone. It survives app restarts so "Always trust" on the
     * receiving phone keeps matching this sender.
     */
    @Synchronized
    fun instanceId(context: Context): String {
        cachedInstanceId?.let { return it }
        val prefs = prefs(context)
        val existing = prefs.getString(KEY_INSTANCE_ID, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= 64 }
        val id = existing ?: UUID.randomUUID().toString()
        if (existing == null) prefs.edit().putString(KEY_INSTANCE_ID, id).apply()
        cachedInstanceId = id
        return id
    }

    /** Remembers a phone that just received files, so the next send is one tap. */
    fun rememberPeer(context: Context, peer: LanPeer) {
        if (peer.host.isBlank()) return
        ensureLoaded(context)
        // Incognito keeps no record of who this phone talked to.
        if (_incognitoMode.value) return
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

    fun setScratchpadCollapsed(context: Context, collapsed: Boolean) {
        prefs(context).edit().putBoolean(KEY_SCRATCHPAD_COLLAPSED, collapsed).apply()
        _scratchpadCollapsed.value = collapsed
        loaded = true
    }

    fun setRecentPhonesCollapsed(context: Context, collapsed: Boolean) {
        prefs(context).edit().putBoolean(KEY_RECENT_PHONES_COLLAPSED, collapsed).apply()
        _recentPhonesCollapsed.value = collapsed
        loaded = true
    }

    fun setTrustedDevicesCollapsed(context: Context, collapsed: Boolean) {
        prefs(context).edit().putBoolean(KEY_TRUSTED_DEVICES_COLLAPSED, collapsed).apply()
        _trustedDevicesCollapsed.value = collapsed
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
        ensureLoaded(context)
        // Incognito leaves no record of trusted devices.
        if (_incognitoMode.value) return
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

    /** Removes one legacy name-trusted phone without touching the rest of the list. */
    fun removeTrustedPeer(context: Context, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val prefs = prefs(context)
        val kept = readTrusted(prefs)
            .filterNot { it.name.equals(trimmed, ignoreCase = true) }
        writeTrusted(prefs, kept)
        _trustedPeers.value = kept.map { it.name }
        loaded = true
    }

    /**
     * Remembers a device by persistent id. Called when the user picks "Always trust"
     * on the one-tap prompt, so this id skips prompts from then on.
     */
    fun trustDevice(context: Context, id: String, name: String, kind: String) {
        val cleanId = id.trim().take(128)
        if (cleanId.isEmpty()) return
        ensureLoaded(context)
        // Incognito leaves no record of trusted devices.
        if (_incognitoMode.value) return
        val cleanName = name.trim().take(40).ifBlank {
            if (kind == DEVICE_KIND_PC) "Browser" else "Kineto phone"
        }
        val prefs = prefs(context)
        val now = System.currentTimeMillis()
        val devices = readTrustedDevices(prefs)
            .filterNot { it.id == cleanId }
            .toMutableList()
        devices.add(0, TrustedDevice(cleanId, cleanName, kind, now))
        val kept = devices.take(50)
        writeTrustedDevices(prefs, kept)
        _trustedDevices.value = kept
        loaded = true
    }

    /** True when this persistent device id was trusted with "Always trust". */
    fun isTrustedDevice(context: Context, id: String, kind: String? = null): Boolean {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return false
        return readTrustedDevices(prefs(context)).any {
            it.id == cleanId && (kind == null || it.kind == kind)
        }
    }

    /** Drops one trusted device and any remembered session token for it. */
    fun removeTrustedDevice(context: Context, id: String) {
        val prefs = prefs(context)
        val kept = readTrustedDevices(prefs).filterNot { it.id == id }
        writeTrustedDevices(prefs, kept)
        removeTrustedTokensForClient(context, id)
        _trustedDevices.value = kept
        loaded = true
    }

    // ------------------------------------------------------ trusted session tokens

    fun addTrustedToken(
        context: Context,
        tokenHash: String,
        clientId: String,
        name: String,
        expiresAt: Long,
        clipboardSync: Boolean = true
    ) {
        if (tokenHash.isBlank()) return
        val prefs = prefs(context)
        val now = System.currentTimeMillis()
        val kept = readTrustedTokens(prefs)
            .filterNot { it.tokenHash == tokenHash || it.expiresAt <= now }
            .toMutableList()
        kept.add(0, TrustedToken(tokenHash, clientId, name, expiresAt, clipboardSync))
        writeTrustedTokens(prefs, kept.take(32))
    }

    /**
     * Drops stale or corrupted legacy trust tokens at startup. A token must have a
     * valid SHA-256 hash, a live expiry and a matching trusted device entry. Old
     * entries can then never mask a valid PIN.
     */
    fun pruneTrustedTokens(context: Context) {
        val prefs = prefs(context)
        val now = System.currentTimeMillis()
        val deviceIds = readTrustedDevices(prefs).map { it.id }.toSet()
        val raw = readTrustedTokens(prefs)
        val kept = raw.filter { token ->
            token.expiresAt > now &&
                token.clientId.isNotBlank() &&
                token.clientId in deviceIds &&
                HASH_PATTERN.matches(token.tokenHash)
        }.take(32)
        if (kept.size != raw.size || kept != raw) {
            writeTrustedTokens(prefs, kept)
        }
    }

    fun trustedTokens(context: Context): List<TrustedToken> {
        val now = System.currentTimeMillis()
        return readTrustedTokens(prefs(context)).filter { it.expiresAt > now }
    }

    fun removeTrustedToken(context: Context, tokenHash: String) {
        val prefs = prefs(context)
        writeTrustedTokens(prefs, readTrustedTokens(prefs).filterNot { it.tokenHash == tokenHash })
    }

    fun removeTrustedTokensForClient(context: Context, clientId: String) {
        val prefs = prefs(context)
        writeTrustedTokens(prefs, readTrustedTokens(prefs).filterNot { it.clientId == clientId })
    }

    fun clearTrustedTokens(context: Context) {
        prefs(context).edit().remove(KEY_TRUSTED_TOKENS).apply()
    }

    private fun readTrustedTokens(prefs: SharedPreferences): List<TrustedToken> {
        val raw = prefs.getString(KEY_TRUSTED_TOKENS, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                val hash = obj.optString("hash").takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                TrustedToken(
                    tokenHash = hash,
                    clientId = obj.optString("clientId"),
                    name = obj.optString("name"),
                    expiresAt = obj.optLong("expiresAt", 0L),
                    clipboardSync = obj.optBoolean("clipboardSync", true)
                )
            }
        } catch (e: JSONException) {
            emptyList()
        }
    }

    private fun writeTrustedTokens(prefs: SharedPreferences, tokens: List<TrustedToken>) {
        val array = JSONArray()
        tokens.forEach { token ->
            array.put(
                JSONObject()
                    .put("hash", token.tokenHash)
                    .put("clientId", token.clientId)
                    .put("name", token.name)
                    .put("expiresAt", token.expiresAt)
                    .put("clipboardSync", token.clipboardSync)
            )
        }
        prefs.edit().putString(KEY_TRUSTED_TOKENS, array.toString()).apply()
    }

    fun forgetTrustedDevices(context: Context) {
        prefs(context).edit().remove(KEY_TRUSTED_DEVICES).apply()
        _trustedDevices.value = emptyList()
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
        } catch (e: JSONException) {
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
        } catch (e: JSONException) {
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

    private fun readTrustedDevices(prefs: SharedPreferences): List<TrustedDevice> {
        val raw = prefs.getString(KEY_TRUSTED_DEVICES, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                val id = obj.optString("id").takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val storedName = obj.optString("name").takeIf { it.isNotBlank() }
                    ?: "Paired device"
                TrustedDevice(
                    id = id,
                    name = if (storedName.endsWith("browser", ignoreCase = true)) {
                        "Browser"
                    } else {
                        storedName
                    },
                    kind = obj.optString("kind", DEVICE_KIND_PHONE),
                    at = obj.optLong("at", 0L)
                )
            }.sortedByDescending { it.at }
        } catch (e: JSONException) {
            emptyList()
        }
    }

    private fun writeTrustedDevices(prefs: SharedPreferences, devices: List<TrustedDevice>) {
        val array = JSONArray()
        devices.forEach { device ->
            array.put(
                JSONObject()
                    .put("id", device.id)
                    .put("name", device.name)
                    .put("kind", device.kind)
                    .put("at", device.at)
            )
        }
        prefs.edit().putString(KEY_TRUSTED_DEVICES, array.toString()).apply()
    }

    /**
     * Password that protects the local HTTPS key file. It is random for each install and
     * kept only in this app's private settings, so it is never written in the source code.
     */
    @Synchronized
    fun keystorePassword(context: Context): String {
        prefs(context).getString(KEY_KEYSTORE_PASSWORD, null)
            ?.takeIf { it.isNotEmpty() }?.let { return it }
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        val created = Base64.encodeToString(bytes, Base64.NO_WRAP)
        prefs(context).edit().putString(KEY_KEYSTORE_PASSWORD, created).commit()
        return created
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
}
