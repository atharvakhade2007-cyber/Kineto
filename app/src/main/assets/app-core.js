"use strict";


    const state = {
        session: false,
        bootPin: "",
        clipboardTouched: false,
        eventSource: null,
        reconnectTimer: null,
        reconnectDelay: 1000,
        transport: "",
        incognito: false,
        certInfo: null,
        authInfo: {},
        clipboardSync: true,
        connected: true,
        files: [],
        selected: new Set(),
        etag: null,
        pollTimer: null,
        filePollTimer: null,
        downloading: false,
        uploading: false,
        autoSave: false,
        filesReady: false,
        seenFileIds: new Set(),
        autoSaveQueue: [],
        clipboardAt: 0,
        clipboardVersion: -1,
        clipboardSource: "NONE",
        clipboardDirty: false,
        scratchVersion: -1,
        scratchAt: 0,
        scratchSource: "NONE",
        scratchIncognito: false,
        scratchDirty: false,
        scratchTimer: null,
        playback: {},
        player: null,
        playingId: null,
        playerFile: null,
        playerKey: "",
        playerLastSyncAt: 0,
        pip: false,
        tab: "files",
        filter: "all",
        activeFileId: null,
        history: [],
        historyOpen: false,
        historyFilter: "all",
        historyDownloaded: new Set(),
        paletteOpen: false,
        paletteIndex: 0,
        paletteItems: [],
        settingsOpen: false,
        drawerOpen: false,
        reduceMotion: false,
        clipboardRecent: [],
        prevStatus: {},
        completedAcks: new Set(),
        failedAcks: new Set(),
        incognitoCleared: false,
        playerNoticeTimer: null,
        playerRetryTimer: null,
        playerRetries: 0,
        playerBuffering: false,
        queueSig: "",
        uploadOffsets: new Map(),
        uploadTasks: new Map(),
        uploadRows: new Set(),
        uploadTimers: new Set(),
        uploadEpoch: 0,
        streamSourceId: newStreamSourceId(),
        streamSessions: new Map(),
        streamUploadQueue: [],
        streamEarlyRequests: [],
        streamStarting: 0,
        streamActiveUploads: 0,
        filesSeq: 0,
        filesController: null,
        sessionEpoch: 0,
        sessionController: null,
        savedNames: new Set(),
        duplicatePrompt: null,
        duplicateTimer: null,
        activeTransferSig: ""
    };

    // Keep this list identical to Android VideoRules.VIDEO_EXTENSIONS so the PC page
    // and the phone prompt/preview agree on what counts as a video.
    const VIDEO_TYPES = ["mp4", "mkv", "mov", "avi", "webm", "m4v", "3gp", "wmv", "flv", "mpeg", "mpg", "ts"];
    const BROWSER_VIDEO_TYPES = ["mp4", "webm", "mov", "m4v", "ogv"];
    const PROMPT_POLL_TTL_MS = 65000;
    const DUPLICATE_PROMPT_TTL_MS = 15000;
    const SAVED_NAMES_KEY = "kineto_saved_names";
    const AUDIO_TYPES = ["mp3", "m4a", "wav", "ogg", "aac"];
    const IMAGE_EXTS = ["png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "heic", "heif", "avif"];
    const DOC_EXTS = ["pdf", "txt", "md", "csv", "json", "xml", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf", "zip", "rar", "7z"];
    const DOWNLOADABLE_EXTENSIONS = new Set([
        "png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "heic", "heif", "avif", "ico",
        "tif", "tiff", "mp4", "mov", "webm", "mkv", "avi", "m4v", "3gp",
        "mp3", "m4a", "wav", "flac", "ogg", "oga", "opus", "aac",
        "pdf", "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "iso",
        "apk", "exe", "msi", "dmg", "deb", "rpm",
        "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp",
        "txt", "md", "csv", "json", "xml", "epub", "mobi", "ics", "vcf",
        "mpg", "mpeg", "wmv", "flv", "psd", "ai", "eps", "ttf", "otf", "woff", "woff2"
    ]);
    const DIRECT_MEDIA_HOSTS = new Set([
        "i.imgur.com", "imgur.com", "images.unsplash.com", "media.tenor.com",
        "i.redd.it", "pbs.twimg.com", "cdn.discordapp.com", "media.giphy.com"
    ]);
    const AUTO_SAVE_KEY = "kineto_auto_save";
    const PLAYBACK_KEY = "kineto_playback_v1";
    const PLAYBACK_MIN_MS = 5000;
    const PLAYBACK_FINISH_RATIO = 0.95;
    const PLAYBACK_SYNC_INTERVAL_MS = 4000;
    const PLAYER_RETRY_DELAY_MS = 6000;
    const PLAYER_MAX_AUTO_RETRIES = 3;
    const CLIP_RECENT_KEY = "kineto_clip_recent";
    const HISTORY_DOWNLOADED_KEY = "kineto_history_downloaded";
    const REDUCE_MOTION_KEY = "kineto_reduce_motion";
    const THEME_KEY = "kineto_theme";
    const CLIENT_KEY = "kineto_client_id";
    const uploadQueue = [];
    const rowCache = new Map();
    const queueRowCache = new Map();

    const el = (id) => document.getElementById(id);
    const pinView = el("pinView"), appView = el("appView"), pinBox = el("pinBox");
    const pinForm = el("pinForm"), pinInput = el("pinInput"), pinHint = el("pinHint");
    const pinRevealBtn = el("pinRevealBtn");
    const connectBtn = el("connectBtn"), pinGuestBtn = el("pinGuestBtn");
    const modeTrustedBtn = el("modeTrustedBtn"), modePinBtn = el("modePinBtn"), modeNote = el("modeNote");
    const sessionClipboard = el("sessionClipboard"), sessionClipboardLabel = el("sessionClipboardLabel");
    const deviceNameEl = el("deviceName"), phonePill = el("phonePill"), syncDot = el("syncDot");
    const tabRail = el("tabRail"), tabThumb = el("tabThumb"), queueDot = el("queueDot");
    const tabBtns = Array.from(document.querySelectorAll(".tab-btn"));
    const tabFiles = el("tabFiles"), tabNotes = el("tabNotes"), tabQueue = el("tabQueue");
    const paletteBtn = el("paletteBtn"), refreshBtn = el("refreshBtn"), settingsBtn = el("settingsBtn"), lockBtn = el("lockBtn");
    const dropZone = el("dropZone"), chooseBtn = el("chooseBtn"), folderBtn = el("folderBtn");
    const fileInput = el("fileInput"), folderInput = el("folderInput"), uploadList = el("uploadList");
    const filterPills = Array.from(document.querySelectorAll(".filter-pill[data-filter]"));
    const fileCount = el("fileCount"), fileList = el("fileList"), emptyState = el("emptyState");
    const emptyTitle = el("emptyTitle"), emptyText = el("emptyText"), downloadAllBtn = el("downloadAllBtn");
    const clearFinishedInlineBtn = el("clearFinishedInlineBtn");
    const bulkBar = el("bulkBar"), bulkCount = el("bulkCount"), bulkDownloadBtn = el("bulkDownloadBtn"), bulkRemoveBtn = el("bulkRemoveBtn"), bulkClearBtn = el("bulkClearBtn");
    const clipboardCard = el("clipboardCard"), clipboardInput = el("clipboardInput"), clipboardStatus = el("clipboardStatus");
    const clipboardCopyBtn = el("clipboardCopyBtn"), clipboardSendBtn = el("clipboardSendBtn"), clipboardClearBtn = el("clipboardClearBtn");
    const clipboardLinkActions = el("clipboardLinkActions"), clipboardOpenLinkBtn = el("clipboardOpenLinkBtn");
    const clipboardSaveLinkBtn = el("clipboardSaveLinkBtn"), clipboardLinkNote = el("clipboardLinkNote");
    const clipboardRecentList = el("clipboardRecentList"), clipboardRecentEmpty = el("clipboardRecentEmpty");
    const scratchpadInput = el("scratchpadInput"), scratchStatus = el("scratchStatus"), scratchMeta = el("scratchMeta");
    const scratchWordCount = el("scratchWordCount"), scratchpadCopyBtn = el("scratchpadCopyBtn"), scratchpadClearBtn = el("scratchpadClearBtn");
    const autoSaveToggle = el("autoSaveToggle"), setAutoSave = el("setAutoSave");
    const queueActiveCount = el("queueActiveCount"), queueSpeed = el("queueSpeed"), queueCompletedCount = el("queueCompletedCount");
    const activeCount = el("activeCount"), completedCount = el("completedCount");
    const activeList = el("activeList"), activeEmpty = el("activeEmpty"), doneList = el("doneList"), doneEmpty = el("doneEmpty");
    const clearFinishedBtn = el("clearFinishedBtn"), clearQueueBtn = el("clearQueueBtn"), historyOpenBtn = el("historyOpenBtn");
    const drawerScrim = el("drawerScrim"), quickDrawer = el("quickDrawer"), drawerCloseBtn = el("drawerCloseBtn");
    const drawerClipboardInput = el("drawerClipboardInput"), drawerScratchpadInput = el("drawerScratchpadInput");
    const drawerClipboardCopyBtn = el("drawerClipboardCopyBtn"), drawerClipboardSendBtn = el("drawerClipboardSendBtn");
    const drawerScratchWordCount = el("drawerScratchWordCount"), drawerScratchStatus = el("drawerScratchStatus");
    const settingsModal = el("settingsModal"), settingsCloseBtn = el("settingsCloseBtn");
    const settingsConnection = el("settingsConnection"), settingsLockBtn = el("settingsLockBtn");
    const clearLocalBtn = el("clearLocalBtn"), setReduceMotion = el("setReduceMotion");
    const themeChoiceBtns = Array.from(document.querySelectorAll("[data-theme-choice]"));
    const trustGuideToggle = el("trustGuideToggle"), trustGuideBody = el("trustGuideBody");
    const copyCmdBtns = Array.from(document.querySelectorAll(".copy-cmd"));
    const paletteModal = el("paletteModal"), paletteInput = el("paletteInput"), paletteList = el("paletteList");
    const historyModal = el("historyModal"), historyCloseBtn = el("historyCloseBtn"), historyRefreshBtn = el("historyRefreshBtn");
    const historyList = el("historyList"), historyEmpty = el("historyEmpty"), historyCount = el("historyCount");
    const historyTabs = Array.from(document.querySelectorAll(".filter-pill[data-hfilter]"));
    const playerLayer = el("playerLayer"), playerBackdrop = el("playerBackdrop"), playerSlot = el("playerSlot");
    const playerName = el("playerName"), pipTitle = el("pipTitle"), pipTime = el("pipTime");
    const playerStatus = el("playerStatus"), playerStatusText = el("playerStatusText");
    const playerRetryBtn = el("playerRetryBtn"), playerDownloadBtn = el("playerDownloadBtn");
    const resumePill = el("resumePill"), playerMinBtn = el("playerMinBtn"), playerCloseBtn = el("playerCloseBtn");
    const pipRestoreBtn = el("pipRestoreBtn"), pipCloseBtn = el("pipCloseBtn");
    const dropOverlay = el("dropOverlay"), toasts = el("toasts");
    const activeTransferPanel = el("activeTransferPanel"), activeTransferList = el("activeTransferList");
    const activeTransferSummary = el("activeTransferSummary");
    const duplicateModal = el("duplicateModal"), duplicateText = el("duplicateText");
    const duplicateSkipBtn = el("duplicateSkipBtn"), duplicateAutoBtn = el("duplicateAutoBtn");
    const duplicateOverwriteBtn = el("duplicateOverwriteBtn");

    if (location.protocol === "https:") el("certHint").hidden = false;

    /* ---------------- helpers ---------------- */

    function toast(message, kind) {
        const item = document.createElement("div");
        item.className = "toast" + (kind ? " " + kind : "");
        item.textContent = message;
        toasts.appendChild(item);
        setTimeout(() => {
            item.classList.add("out");
            setTimeout(() => item.remove(), 260);
        }, 3600);
    }

    function newStreamSourceId() {
        const random = (window.crypto && crypto.randomUUID)
            ? crypto.randomUUID()
            : Date.now().toString(36) + "-" + Math.random().toString(36).slice(2, 12);
        return "tab-" + random;
    }

    function loadClientId() {
        try {
            let value = localStorage.getItem(CLIENT_KEY);
            if (!value || value.length < 8) {
                const random = (window.crypto && crypto.randomUUID)
                    ? crypto.randomUUID()
                    : Date.now().toString(36) + "-" + Math.random().toString(36).slice(2, 12);
                value = "pc-" + random;
                localStorage.setItem(CLIENT_KEY, value);
            }
            return value;
        } catch (error) {
            return "pc-" + Date.now().toString(36) + "-" + Math.random().toString(36).slice(2, 10);
        }
    }

    function detectClientName() {
        const ua = navigator.userAgent || "";
        let browser = "Browser";
        if (/Edg\//.test(ua)) browser = "Edge";
        else if (/OPR\//.test(ua)) browser = "Opera";
        else if (/Firefox\//.test(ua)) browser = "Firefox";
        else if (/Chrome\//.test(ua)) browser = "Chrome";
        else if (/Safari\//.test(ua)) browser = "Safari";
        let os = "";
        if (/Windows/.test(ua)) os = "Windows";
        else if (/Mac OS X/.test(ua) || /Macintosh/.test(ua)) os = "macOS";
        else if (/Android/.test(ua)) os = "Android";
        else if (/iPhone|iPad/.test(ua)) os = "iOS";
        else if (/Linux/.test(ua)) os = "Linux";
        return os ? browser + " on " + os : browser;
    }

    const clientId = loadClientId();
    const clientName = detectClientName();

    function clientHeaders(extra) {
        const headers = Object.assign({}, extra || {});
        headers["X-Kineto-Client-Id"] = clientId;
        headers["X-Kineto-Client-Name"] = clientName;
        return headers;
    }

    function clientQuery() { return "cid=" + encodeURIComponent(clientId); }
    function hasAccess() { return !!state.session; }

    function setPinReveal(reveal) {
        if (!pinInput || !pinRevealBtn) return;
        pinInput.type = reveal ? "text" : "password";
        pinRevealBtn.textContent = reveal ? "Hide" : "Show";
        pinRevealBtn.setAttribute("aria-pressed", String(!!reveal));
        pinRevealBtn.setAttribute("aria-label", reveal ? "Hide PIN" : "Show PIN");
    }

    function prefersReduced() {
        return document.documentElement.classList.contains("reduce-motion");
    }

    function transportLabel() {
        if (state.transport) return state.transport;
        const host = location.hostname;
        return (host === "localhost" || host === "127.0.0.1" || host === "::1")
            ? "USB (ADB reverse)"
            : "Wi-Fi/LAN";
    }

    // Mirror of Android TransferFormat.kt: SI bytes (1 KB = 1,000 B) and adaptive ETA.
    const TransferFormat = {
        bytes(bytes, zeroText) {
            const value = Number(bytes) || 0;
            if (value <= 0) return zeroText || "0 B";
            if (value >= 1e12) return (value / 1e12).toFixed(1) + " TB";
            if (value >= 1e9) return (value / 1e9).toFixed(1) + " GB";
            if (value >= 1e6) return (value / 1e6).toFixed(1) + " MB";
            if (value >= 1e3) return (value / 1e3).toFixed(1) + " KB";
            return Math.round(value) + " B";
        },
        perSecond(bps) {
            const value = Number(bps) || 0;
            if (value <= 0) return "0 MB/s";
            if (value >= 1e9) {
                const gb = value / 1e9;
                return (gb >= 10 ? gb.toFixed(0) : gb.toFixed(1)) + " GB/s";
            }
            if (value >= 1e6) {
                const mb = value / 1e6;
                return (mb >= 100 ? mb.toFixed(0) : mb.toFixed(1)) + " MB/s";
            }
            if (value >= 1e3) return Math.round(value / 1e3) + " KB/s";
            return Math.round(value) + " B/s";
        },
        eta(seconds) {
            const total = Math.max(0, Math.round(Number(seconds) || 0));
            if (total < 60) return total + "s";
            const minutes = Math.floor(total / 60);
            if (total < 3600) return String(minutes).padStart(2, "0") + ":" + String(total % 60).padStart(2, "0");
            return Math.floor(total / 3600) + ":" + String(Math.floor((total % 3600) / 60)).padStart(2, "0");
        }
    };

    // Clamped rolling speed window, matching TransferRateWindow.kt.
    function createRateWindow() {
        const minSpanMs = 500, minSamples = 3, windowMs = 3000, maxGapMs = 5000, minStepMs = 80;
        const maxSpeed = 1e10;
        let samples = [], lastBytes = -1;
        function currentSpeed() {
            if (samples.length < minSamples) return 0;
            const first = samples[0], last = samples[samples.length - 1];
            const span = last.at - first.at;
            if (span < minSpanMs) return 0;
            const delta = last.bytes - first.bytes;
            if (delta <= 0) return 0;
            const speed = (delta * 1000) / span;
            if (!Number.isFinite(speed)) return 0;
            return Math.max(0, Math.min(maxSpeed, speed));
        }
        return {
            add(now, bytes) {
                const value = Math.max(0, Number(bytes) || 0);
                if (lastBytes >= 0 && value < lastBytes) samples = [];
                lastBytes = value;
                const last = samples[samples.length - 1];
                if (last) {
                    const dt = now - last.at;
                    if (dt <= 0 || dt < minStepMs) return currentSpeed();
                    if (dt > maxGapMs) samples = [];
                }
                samples.push({ at: now, bytes: value });
                while (samples.length > 2 && now - samples[0].at > windowMs) samples.shift();
                while (samples.length > 16) samples.shift();
                return currentSpeed();
            },
            reset() { samples = []; lastBytes = -1; }
        };
    }

    function formatClock(seconds) {
        const total = Math.max(0, Math.floor(Number(seconds) || 0));
        return Math.floor(total / 60) + ":" + String(total % 60).padStart(2, "0");
    }

    function isActiveStatus(status) {
        return status === "SENDING" || status === "DOWNLOADING" || status === "RECEIVING" ||
            status === "SAVING" || status === "COMMITTING";
    }

    function isCompletedStatus(status) {
        return status === "COMPLETED" || status === "SENT" || status === "RECEIVED";
    }

    function fileBytesSent(file) {
        if (!file) return 0;
        const raw = file.bytesTransferred != null ? file.bytesTransferred
            : (file.bytesSent != null ? file.bytesSent : 0);
        return Math.max(0, Number(raw) || 0);
    }

    function fileTotalBytes(file) {
        if (!file) return 0;
        const raw = file.sizeBytes != null ? file.sizeBytes
            : (file.totalBytes != null ? file.totalBytes : 0);
        return Math.max(0, Number(raw) || 0);
    }

    // Final status comes from explicit completion/failure events only. Reaching 100%
    // received bytes is not completion: the phone still has to save and commit the file.
    function normalizeFileStatus(file) {
        if (state.failedAcks.has(file.id) || file.failed === true || file.status === "FAILED") return "FAILED";
        if (state.completedAcks.has(file.id)) return "COMPLETED";
        if (file.completed === true || file.acknowledged === true || file.ack === true || file.done === true) return "COMPLETED";
        return file.status;
    }

    function normalizeFile(file) {
        const status = normalizeFileStatus(file);
        return status === file.status ? file : Object.assign({}, file, { status: status });
    }

    function acknowledgeTransferComplete(id) {
        if (!id) return;
        state.completedAcks.add(String(id));
        state.failedAcks.delete(String(id));
        let changed = false;
        state.files = state.files.map((file) => {
            if (file.id !== id) return file;
            if (isCompletedStatus(file.status)) return file;
            changed = true;
            const size = fileTotalBytes(file);
            const bytes = size > 0 ? size : fileBytesSent(file);
            return Object.assign({}, file, {
                status: "COMPLETED",
                bytesTransferred: bytes,
                bytesSent: bytes,
                failed: false
            });
        });
        if (changed) renderAll();
    }

    function acknowledgeTransferFailed(id, error) {
        if (!id) return;
        state.failedAcks.add(String(id));
        state.completedAcks.delete(String(id));
        let changed = false;
        state.files = state.files.map((file) => {
            if (file.id !== id) return file;
            if (file.status === "FAILED") return file;
            changed = true;
            return Object.assign({}, file, {
                status: "FAILED",
                failed: true,
                error: error || file.error || "Transfer failed"
            });
        });
        if (changed) renderAll();
    }

    function statusLabel(status, phase) {
        if (isCompletedStatus(status)) return "Done";
        if (status === "SAVING" || phase === "SAVING") return "Saving";
        if (status === "COMMITTING" || phase === "COMMITTING") return "Committing";
        if (status === "RECEIVING" || status === "DOWNLOADING") return "Receiving";
        if (status === "SENDING") return "Sending";
        if (status === "PAUSED") return "Paused";
        if (status === "FAILED") return "Failed";
        return "Queued";
    }

    function statusClass(status) {
        if (status === "FAILED") return "failed";
        if (isCompletedStatus(status)) return "sent";
        if (isActiveStatus(status)) return "sending";
        return "queued";
    }

    function progressSnapshot(file) {
        const total = fileTotalBytes(file);
        const sent = fileBytesSent(file);
        const status = file.status || "QUEUED";
        const completed = isCompletedStatus(status);
        const failed = status === "FAILED";
        const done = completed && total > 0 ? Math.max(sent, total) : (total > 0 ? Math.min(sent, total) : sent);
        let percent = 0;
        if (completed && total <= 0) percent = 100;
        else if (total > 0) percent = Math.max(0, Math.min(100, (done / total) * 100));
        // Do not show 100% while the bytes are still being saved/committed.
        if (!completed && total > 0 && done >= total) percent = 99;
        const rounded = Math.round(percent);
        const label = statusLabel(status, file.phase);
        const readout = total > 0
            ? TransferFormat.bytes(done) + " / " + TransferFormat.bytes(total)
            : (completed ? TransferFormat.bytes(done) : "Size unknown");
        const exact = total > 0 ? done + " / " + total + " bytes" : "";
        return { total, sent, done, percent, rounded, label, readout, exact, completed, failed };
    }

    function updateProgressWidget(entry, file) {
        const p = progressSnapshot(file);
        const wrapper = entry.progressWrap;
        const name = file.fileName || "file";
        wrapper.dataset.status = file.status || "QUEUED";
        wrapper.setAttribute("aria-label", name + " transfer progress");
        wrapper.setAttribute("aria-valuemin", "0");
        wrapper.setAttribute("aria-valuemax", "100");
        wrapper.setAttribute("aria-valuenow", String(p.rounded));
        wrapper.setAttribute(
            "aria-valuetext",
            p.rounded + "%, " + p.label + ", " + p.readout + (p.exact ? " (" + p.exact + ")" : "")
        );
        wrapper.title = p.readout + " · " + p.rounded + "% · " + p.label;
        entry.fill.style.width = p.percent.toFixed(1) + "%";
        if (entry.readout.textContent !== p.readout) entry.readout.textContent = p.readout;
        const pctText = p.rounded + "%";
        if (entry.pct.textContent !== pctText) entry.pct.textContent = pctText;
    }

    function typeLabel(mime) {
        const type = (mime || "").toLowerCase();
        if (type.startsWith("image/")) return "Image";
        if (type.startsWith("video/")) return "Video";
        if (type.startsWith("audio/")) return "Audio";
        if (type.startsWith("text/")) return "Text";
        if (type.indexOf("pdf") >= 0) return "PDF";
        if (type.indexOf("zip") >= 0 || type.indexOf("rar") >= 0 || type.indexOf("compress") >= 0) return "Archive";
        if (type.indexOf("word") >= 0) return "Document";
        if (type.indexOf("sheet") >= 0 || type.indexOf("excel") >= 0) return "Spreadsheet";
        return "File";
    }

    function fileExt(name) {
        const value = String(name || "").toLowerCase();
        const dot = value.lastIndexOf(".");
        return dot >= 0 ? value.slice(dot + 1) : "";
    }

    function mediaKind(file) {
        if (isVideoLike(file)) return "video";
        const extension = fileExt(file && (file.fileName || file.name));
        if (AUDIO_TYPES.indexOf(extension) >= 0) return "audio";
        const mime = String((file && (file.mimeType || file.type)) || "").toLowerCase();
        if (mime.startsWith("audio/")) return "audio";
        return null;
    }

    function canBrowserPreview(file) {
        if (!isVideoLike(file)) return true;
        const extension = fileExt(file && (file.fileName || file.name));
        const mime = String((file && (file.mimeType || file.type)) || "").toLowerCase();
        return BROWSER_VIDEO_TYPES.indexOf(extension) >= 0 ||
            mime === "video/mp4" || mime === "video/webm" || mime === "video/quicktime";
    }

    function fileCategory(file) {
        const mime = String(file.mimeType || "").toLowerCase();
        const ext = fileExt(file.fileName);
        if (mime.startsWith("video/") || VIDEO_TYPES.indexOf(ext) >= 0) return "videos";
        if (mime.startsWith("image/") || IMAGE_EXTS.indexOf(ext) >= 0) return "images";
        if (mime.startsWith("audio/") || AUDIO_TYPES.indexOf(ext) >= 0) return "audio";
        if (mime.startsWith("text/") || /pdf|word|excel|sheet|document|json|xml|csv|zip|rar/.test(mime) || DOC_EXTS.indexOf(ext) >= 0) return "docs";
        return "other";
    }

    function matchesFilter(file) {
        return state.filter === "all" || fileCategory(file) === state.filter;
    }

    function fileTypeGlyph(file) {
        const category = fileCategory(file);
        const ext = fileExt(file.fileName);
        if (category === "videos") return "VID";
        if (category === "images") return "IMG";
        if (category === "audio") return "AUD";
        if (ext === "pdf") return "PDF";
        if (ext === "zip" || ext === "rar" || ext === "7z") return "ZIP";
        if (ext === "apk") return "APK";
        if (category === "docs") return "DOC";
        return "FILE";
    }

    function setConnected(connected) {
        state.connected = !!connected;
        syncDot.classList.toggle("off", !connected);
        phonePill.title = connected ? "Connected phone" : "Reconnecting to the phone";
        [el("clipboardDot"), el("scratchDot"), el("drawerClipboardDot"), el("drawerScratchDot")].forEach((dot) => {
            if (dot) dot.classList.toggle("off", !connected);
        });
    }

    function setHint(text, warn) {
        pinHint.textContent = text;
        pinHint.classList.toggle("warn", !!warn);
    }

    function applyDeviceName(name) {
        const cleaned = String(name || "").trim() || "Android device";
        deviceNameEl.textContent = cleaned + " · " + transportLabel();
        deviceNameEl.title = cleaned + " · " + transportLabel();
    }

    function updateCertIndicator() {
        const info = state.certInfo || {};
        const fp = String(info.fingerprint || "");
        const secure = location.protocol === "https:";
        const trust = fp
            ? "Runtime trust: " + (window.isSecureContext ? "browser accepted this page" : "not a secure context")
            : "Runtime trust: certificate not prepared";
        const text = fp
            ? "Certificate SHA-256: " + fp + " · " + (secure ? "HTTPS active" : "HTTPS off (HTTP)") + " · " + trust
            : "Certificate fingerprint unavailable until HTTPS is prepared.";
        const settingsCert = el("settingsCert");
        if (settingsCert) settingsCert.textContent = text;
        const gateFp = el("gateCertFingerprint");
        if (gateFp) gateFp.textContent = fp ? " Runtime fingerprint: " + fp : "";
    }

    async function refreshCertInfo() {
        try {
            const response = await fetch("/api/cert", { credentials: "same-origin", cache: "no-store" });
            if (!response.ok) throw new Error("HTTP " + response.status);
            state.certInfo = await response.json();
        } catch (error) {
            state.certInfo = { available: false, fingerprint: "", https: location.protocol === "https:" };
        }
        updateCertIndicator();
    }

    function applyConnectionInfo(info) {
        const data = info || {};
        if (data.transport) state.transport = data.transport;
        if (typeof data.incognito === "boolean") {
            const was = state.incognito;
            state.incognito = data.incognito;
            if (data.incognito && !was) clearWebPrivateData(true);
            if (!data.incognito) state.incognitoCleared = false;
        }
        if (data.fingerprint) {
            state.certInfo = {
                available: !!data.fingerprint,
                fingerprint: data.fingerprint,
                https: !!data.https
            };
            updateCertIndicator();
        }
        if (data.deviceName) applyDeviceName(data.deviceName);
    }

    function applyClipboardAuth(data) {
        if (!data || typeof data !== "object") return;
        const allowed = data.authenticated !== false &&
            data.clipboardSync !== false && data.clipboardSession !== false;
        const wasAllowed = state.clipboardSync;
        state.clipboardSync = allowed;
        clipboardCard.hidden = !allowed;
        // Re-enabling is discovered from /api/auth/status, never by polling /api/clipboard
        // while sync is off. Fetch once after the phone allows it again.
        if (allowed && !wasAllowed) fetchClipboard(true);
    }

    async function refreshAuthInfo() {
        try {
            const response = await fetch("/api/auth/status", {
                headers: clientHeaders(), credentials: "same-origin", cache: "no-store"
            });
            if (!response.ok) return;
            const data = await response.json();
            state.authInfo = Object.assign({}, state.authInfo, data || {});
            applyConnectionInfo(data);
            applyClipboardAuth(data);
        } catch (error) { /* SSE reconnect and slow polling keep trying */ }
    }

    function applyGuideHost() {
        const host = window.location.hostname || "phone-ip";
        const guideHost = el("trustGuideHost");
        if (guideHost) guideHost.textContent = host;
        document.querySelectorAll("#trustGuideBody [data-host-template]").forEach((node) => {
            node.textContent = String(node.dataset.hostTemplate || "").replace(/\{\{HOST\}\}/g, host);
        });
    }

    function setupTrustGuide() {
        applyGuideHost();
        const ua = navigator.userAgent || "";
        const platform = (navigator.userAgentData && navigator.userAgentData.platform) || navigator.platform || "";
        const isWin = /Win/i.test(platform) || /Windows/i.test(ua);
        const isMac = /Mac/i.test(platform) || /Mac OS X|Macintosh/i.test(ua);
        const current = isWin ? "windows" : (isMac ? "macos" : "linux");
        document.querySelectorAll("#trustGuideBody details.guide-os").forEach((details) => {
            if (details.getAttribute("data-os") === current) details.open = true;
        });
    }

    function resolveCopyCommand(btn) {
        const host = window.location.hostname || "phone-ip";
        return String((btn && btn.dataset.copy) || "").replace(/\{\{HOST\}\}/g, host);
    }

    function normalizeLink(raw) {
        const value = String(raw || "").trim();
        if (!value || value.length > 2048 || /\s/.test(value)) return null;
        let parsed;
        try { parsed = new URL(value); } catch (error) { return null; }
        const scheme = parsed.protocol.toLowerCase();
        if (scheme !== "http:" && scheme !== "https:") return null;
        if (!parsed.hostname) return null;
        return value;
    }

    function isDownloadableLink(raw) {
        const value = normalizeLink(raw);
        if (!value) return false;
        let parsed;
        try { parsed = new URL(value); } catch (error) { return false; }
        const host = (parsed.hostname || "").toLowerCase();
        if (DIRECT_MEDIA_HOSTS.has(host)) return true;
        const path = parsed.pathname || "";
        const segment = path.slice(path.lastIndexOf("/") + 1).toLowerCase();
        const dot = segment.lastIndexOf(".");
        if (dot > 0 && dot < segment.length - 1 && DOWNLOADABLE_EXTENSIONS.has(segment.slice(dot + 1))) return true;
        const query = (parsed.search || "").replace(/^\?/, "").toLowerCase();
        if (query) {
            for (const pair of query.split("&")) {
                const key = pair.split("=")[0];
                const rawValue = pair.indexOf("=") >= 0 ? pair.slice(pair.indexOf("=") + 1) : "";
                if (["file", "filename", "download", "name", "format"].indexOf(key) >= 0) {
                    const ext = rawValue.split(".").pop() || "";
                    if (ext !== rawValue && DOWNLOADABLE_EXTENSIONS.has(ext)) return true;
                }
            }
        }
        return false;
    }

