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
    /* ---------------- screens, gate and auth ---------------- */

    function showPinBox(message, warn) {
        pinBox.hidden = false;
        setHint(message || "", !!warn);
        pinInput.focus();
    }

    function stopMedia() {
        if (state.player) closePlayer(true);
    }

    function clearUploadTimers() {
        state.uploadTimers.forEach((entry) => {
            clearTimeout(entry.id);
            try { entry.resolve(); } catch (error) { /* already resolved */ }
        });
        state.uploadTimers.clear();
    }

    /** Stops every in-flight upload request, prompt poll and retry timer at once. */
    function abortInFlightUploads() {
        state.uploadEpoch++;
        state.uploading = false;
        uploadQueue.length = 0;
        state.streamUploadQueue.length = 0;
        closeAllStreamSources();
        clearUploadTimers();
        const rows = Array.from(state.uploadRows);
        state.uploadRows.clear();
        rows.forEach((row) => {
            try { if (row && row.abort) row.abort(); } catch (error) { /* best effort */ }
        });
        state.uploadTasks.clear();
        state.uploadOffsets.clear();
        if (uploadList) {
            uploadList.textContent = "";
            uploadList.hidden = true;
        }
    }

    /** Revokes the current server session and clears the HttpOnly cookie. */
    function logoutSession() {
        try {
            fetch("/api/auth/logout", {
                method: "POST",
                headers: clientHeaders({ "Content-Type": "application/json" }),
                credentials: "same-origin",
                cache: "no-store",
                keepalive: true,
                body: "{}"
            }).catch(() => {});
        } catch (error) { /* best effort */ }
    }

    function requirePin(message) {
        state.session = false;
        state.sessionEpoch++;
        stopMedia();
        stopLiveEvents();
        abortInFlightUploads();
        if (state.duplicatePrompt) finishDuplicatePrompt("skip");
        else if (state.duplicateTimer) { clearTimeout(state.duplicateTimer); state.duplicateTimer = null; }
        state.filesSeq++;
        if (state.filesController) {
            try { state.filesController.abort(); } catch (error) { /* already done */ }
            state.filesController = null;
        }
        if (state.sessionController) {
            try { state.sessionController.abort(); } catch (error) { /* already done */ }
            state.sessionController = null;
        }
        state.downloading = false;
        state.etag = null;
        state.files = [];
        state.completedAcks.clear();
        state.failedAcks.clear();
        state.selected.clear();
        queueRowCache.clear();
        activeList.textContent = "";
        doneList.textContent = "";
        state.queueSig = "";
        state.incognitoCleared = false;
        state.filesReady = false;
        state.seenFileIds.clear();
        state.autoSaveQueue.length = 0;
        state.prevStatus = {};
        rowCache.clear();
        fileList.textContent = "";
        resetClipboard();
        resetScratchpad();
        state.history = [];
        state.historyOpen = false;
        if (historyModal) historyModal.hidden = true;
        closePalette();
        closeSettings();
        closeDrawer();
        if (state.pollTimer) { clearInterval(state.pollTimer); state.pollTimer = null; }
        if (state.filePollTimer) { clearInterval(state.filePollTimer); state.filePollTimer = null; }
        appView.hidden = true;
        pinView.hidden = false;
        showPinBox(message, true);
        pinInput.value = "";
        setPinReveal(false);
        pinInput.focus();
    }

    function updateClipboardOption() {
        const info = state.authInfo || {};
        const phoneAllows = info.clipboardSync !== false;
        sessionClipboard.disabled = !phoneAllows;
        if (!phoneAllows) {
            sessionClipboard.checked = false;
            sessionClipboardLabel.textContent = "Clipboard sync is off on the phone";
        } else {
            if (!state.clipboardTouched) sessionClipboard.checked = true;
            sessionClipboardLabel.textContent = "Sync clipboard for this session";
        }
    }

    function selectMode(mode) {
        state.mode = (mode === "pin" || mode === "guest" || mode === "trusted") ? mode : "pin";
        [modeTrustedBtn, modePinBtn, pinGuestBtn].forEach((btn) => {
            btn.setAttribute("aria-checked", btn.dataset.mode === state.mode ? "true" : "false");
        });
        const ttl = (state.authInfo || {}).guestTtlMinutes || 15;
        if (state.mode === "trusted") modeNote.textContent = "This browser is remembered until you revoke it in Settings on the phone.";
        else if (state.mode === "pin") modeNote.textContent = "You enter the PIN for this tab only. Nothing is remembered.";
        else modeNote.textContent = "Quick access for " + ttl + " minutes, then it locks again.";
    }

    function applyGateOptions(info) {
        state.authInfo = info || {};
        applyConnectionInfo(state.authInfo);
        applyDeviceName(state.authInfo.deviceName);
        const ttlLabel = el("guestTtlLabel");
        if (ttlLabel) ttlLabel.textContent = String(state.authInfo.guestTtlMinutes || 15);
        updateClipboardOption();
        selectMode("pin");
    }

    function showGate() {
        pinView.hidden = false;
        appView.hidden = true;
        if (location.protocol === "https:") el("certHint").hidden = false;
        showPinBox("", false);
    }

    function enterApp() {
        state.session = true;
        state.streamSourceId = newStreamSourceId();
        pinView.hidden = true;
        appView.hidden = false;
        if (history.replaceState) history.replaceState(null, "", location.pathname);
        switchTab("files");
        renderAll();
        startPolling();
        fetchFiles(true);
        fetchClipboard(true);
        fetchScratchpad(true);
        openLiveEvents();
        refreshAuthInfo();
        refreshCertInfo();
        setupTrustGuide();
    }

    function lockApp(message) {
        logoutSession();
        requirePin(message || "Locked. Enter the PIN from the app to reconnect.");
    }

    function pinMessage(data, fallback) {
        if (data && typeof data.message === "string" && data.message) return data.message;
        return fallback;
    }

    async function startSession(options) {
        const opts = options || {};
        const mode = (opts.mode === "pin" || opts.mode === "guest" || opts.mode === "trusted") ? opts.mode : state.mode;
        const body = {
            pin: opts.pin || "",
            mode: mode,
            remember: mode === "trusted",
            clipboardSync: !!(sessionClipboard && sessionClipboard.checked && !sessionClipboard.disabled),
            clientId: clientId,
            clientName: clientName
        };
        let response;
        try {
            response = await fetch("/api/auth/unlock", {
                method: "POST",
                headers: clientHeaders({ "Content-Type": "application/json" }),
                body: JSON.stringify(body),
                credentials: "same-origin",
                cache: "no-store"
            });
        } catch (error) {
            setHint("Cannot reach the phone. Check the link and the network.", true);
            return false;
        }
        let data = {};
        try { data = await response.json(); } catch (error) { data = {}; }
        if (response.status === 401) {
            const left = data.attemptsLeft;
            let message = pinMessage(data, "PIN is not correct. Check the app and try again.");
            if (left && left > 0) message += " " + left + " tr" + (left === 1 ? "y" : "ies") + " left.";
            setHint(message, true);
            pinInput.select();
            return false;
        }
        if (response.status === 429) {
            const wait = data.retryAfter || response.headers.get("Retry-After") || "30";
            if (data.rotated) {
                setHint("Too many wrong PINs. Enter the new PIN from the app.", true);
                pinInput.value = "";
            } else {
                setHint("Too many wrong PINs. Wait " + wait + " seconds, then try again.", true);
            }
            pinInput.focus();
            return false;
        }
        if (response.status === 403) {
            setHint("This page cannot open a session from another origin.", true);
            return false;
        }
        if (response.status === 400) {
            setHint(pinMessage(data, "The request was not valid. Reload the page and try again."), true);
            return false;
        }
        if (!response.ok) {
            setHint("Could not unlock. Try again.", true);
            return false;
        }
        state.session = true;
        applyConnectionInfo(data || {});
        applyDeviceName(data && data.deviceName);
        state.clipboardSync = !(data && data.clipboardSync === false);
        clipboardCard.hidden = !state.clipboardSync;
        return true;
    }

    async function checkSession() {
        try {
            const response = await fetch("/api/auth/status", {
                headers: clientHeaders(), credentials: "same-origin", cache: "no-store"
            });
            if (!response.ok) {
                applyGateOptions({});
                showGate();
                return;
            }
            const data = await response.json();
            state.authInfo = data || {};
            applyConnectionInfo(state.authInfo);
            applyDeviceName(data && data.deviceName);
            if (data && data.authenticated) {
                state.session = true;
                state.clipboardSync = data.clipboardSession !== false && data.clipboardSync !== false;
                clipboardCard.hidden = !state.clipboardSync;
                enterApp();
                return;
            }
            applyGateOptions(state.authInfo);
            showGate();
            if (state.bootPin) {
                const pin = state.bootPin;
                state.bootPin = "";
                pinInput.value = pin;
                connect(pin);
            }
        } catch (error) {
            applyGateOptions({});
            showGate();
        }
    }

    async function connect(rawPin, forcedMode) {
        const pin = String(rawPin || "").replace(/\D/g, "").slice(0, 4);
        if (pin.length !== 4) {
            setHint("The PIN has 4 digits. Check the app.", true);
            pinInput.focus();
            return;
        }
        if (forcedMode) selectMode(forcedMode);
        connectBtn.disabled = true;
        setHint("Unlocking...", false);
        try {
            const ok = await startSession({ pin: pin, mode: state.mode });
            if (!ok) return;
            pinInput.value = "";
            setPinReveal(false);
            setHint("", false);
            enterApp();
        } finally {
            connectBtn.disabled = false;
        }
    }

    /* ---------------- data and polling ---------------- */

    async function fetchFiles(force) {
        if (!hasAccess()) return;
        if (state.filesController) {
            try { state.filesController.abort(); } catch (error) { /* superseded */ }
        }
        const controller = new AbortController();
        state.filesController = controller;
        const seq = ++state.filesSeq;
        const epoch = state.sessionEpoch;
        const current = () => seq === state.filesSeq && epoch === state.sessionEpoch &&
            !controller.signal.aborted && hasAccess();
        const extra = {};
        if (!force && state.etag) extra["If-None-Match"] = state.etag;
        try {
            const response = await fetch("/api/files", {
                headers: clientHeaders(extra), credentials: "same-origin", cache: "no-store",
                signal: controller.signal
            });
            if (!current()) return;
            if (response.status === 304) { setConnected(true); return; }
            if (response.status === 401) { requirePin("Your session ended. Enter the PIN from the app."); return; }
            if (response.status === 429) {
                const wait = response.headers.get("Retry-After") || "30";
                toast("Too many wrong PIN attempts. Wait " + wait + "s.", "error");
                return;
            }
            if (!response.ok) throw new Error("HTTP " + response.status);
            const data = await response.json();
            if (!current()) return;
            state.etag = response.headers.get("ETag");
            state.files = (Array.isArray(data.items) ? data.items : []).map(normalizeFile);
            const ids = new Set(state.files.map((file) => file.id));
            Array.from(state.selected).forEach((id) => { if (!ids.has(id)) state.selected.delete(id); });
            Object.keys(state.prevStatus).forEach((id) => { if (!ids.has(id)) delete state.prevStatus[id]; });

            const arriving = [];
            if (!state.filesReady) {
                state.filesReady = true;
                state.files.forEach((file) => state.seenFileIds.add(file.id));
            } else {
                state.files.forEach((file) => {
                    if (!state.seenFileIds.has(file.id)) {
                        state.seenFileIds.add(file.id);
                        arriving.push(file);
                    }
                });
            }
            setConnected(true);
            renderAll();
            if (arriving.length && state.autoSave) queueAutoSave(arriving);
        } catch (error) {
            if (error && error.name === "AbortError") return;
            if (!current()) return;
            setConnected(false);
        } finally {
            if (state.filesController === controller) state.filesController = null;
        }
    }

    function startPolling() {
        if (state.pollTimer) clearInterval(state.pollTimer);
        if (state.filePollTimer) clearInterval(state.filePollTimer);
        state.filePollTimer = null;
        // Live changes arrive by SSE. This slow timer is only a safety net for a
        // stalled stream or a browser without EventSource.
        state.pollTimer = setInterval(() => {
            if (!document.hidden) {
                fetchFiles(false);
                fetchClipboard(false);
                fetchScratchpad(false);
                refreshAuthInfo();
                if (state.historyOpen) fetchHistory();
            }
        }, 15000);
    }

    function stopLiveEvents() {
        if (state.reconnectTimer) {
            clearTimeout(state.reconnectTimer);
            state.reconnectTimer = null;
        }
        const source = state.eventSource;
        state.eventSource = null;
        if (source) { try { source.close(); } catch (error) { /* already closed */ } }
    }

    function scheduleLiveReconnect() {
        if (state.reconnectTimer || !state.session) return;
        const wait = Math.max(1000, Math.min(30000, Number(state.reconnectDelay) || 1000));
        state.reconnectDelay = Math.min(30000, wait * 2);
        state.reconnectTimer = setTimeout(() => {
            state.reconnectTimer = null;
            openLiveEvents();
        }, wait);
    }

    function probeLiveEventsSession(epoch) {
        fetch("/api/auth/status", {
            headers: clientHeaders(), credentials: "same-origin", cache: "no-store"
        }).then(async (response) => {
            if (epoch !== state.sessionEpoch || !state.session) return;
            if (response.status === 401) {
                requirePin("Your session ended. Enter the PIN from the app.");
                return;
            }
            let data = null;
            try { data = await response.json(); } catch (error) { data = null; }
            if (epoch !== state.sessionEpoch || !state.session) return;
            if (data && data.authenticated === false) {
                requirePin("Your session ended. Enter the PIN from the app.");
                return;
            }
            scheduleLiveReconnect();
        }).catch(() => {
            if (epoch === state.sessionEpoch && state.session) scheduleLiveReconnect();
        });
    }

    function openLiveEvents() {
        if (!state.session || state.eventSource || !("EventSource" in window)) return;
        const epoch = state.sessionEpoch;
        try {
            const source = new EventSource("/api/events?src=" + encodeURIComponent(state.streamSourceId));
            state.eventSource = source;
            const current = () => epoch === state.sessionEpoch && state.session && state.eventSource === source;
            source.onopen = () => {
                if (!current()) return;
                state.reconnectDelay = 1000;
                setConnected(true);
                fetchFiles(false);
                fetchClipboard(false);
                fetchScratchpad(false);
                refreshAuthInfo();
            };
            source.addEventListener("sync", () => {
                if (!current() || document.hidden || !hasAccess()) return;
                fetchFiles(false);
                fetchClipboard(false);
                fetchScratchpad(false);
                if (!state.clipboardSync) refreshAuthInfo();
                if (state.historyOpen) fetchHistory();
            });
            source.addEventListener("stream-request", (event) => {
                if (!current() || !hasAccess()) return;
                let data = null;
                try { data = JSON.parse(event.data); } catch (error) { data = null; }
                if (data) handleStreamRequest(data);
            });
            source.addEventListener("stream-close", (event) => {
                if (!current()) return;
                let data = null;
                try { data = JSON.parse(event.data); } catch (error) { data = null; }
                if (data && data.sessionId) handleStreamClosed(String(data.sessionId));
            });
            source.onerror = () => {
                if (state.eventSource !== source) return;
                try { source.close(); } catch (error) { /* closed */ }
                state.eventSource = null;
                if (epoch !== state.sessionEpoch || !state.session) return;
                setConnected(false);
                // EventSource cannot read a 401 status or send the token header.
                // Probe the session so an expired token goes back to the PIN gate
                // instead of retrying a dead stream forever.
                probeLiveEventsSession(epoch);
            };
        } catch (error) {
            state.eventSource = null;
            if (epoch === state.sessionEpoch) probeLiveEventsSession(epoch);
        }
    }

    /* ---------------- file rows ---------------- */

    function setActiveFile(id) {
        if (!id || !state.files.some((file) => file.id === id)) return;
        state.activeFileId = id;
        rowCache.forEach((entry, rowId) => entry.row.classList.toggle("active", rowId === id));
    }

    function activeFile() { return state.files.find((file) => file.id === state.activeFileId) || null; }

    function moveActiveFile(delta) {
        if (!state.files.length) return;
        let index = state.files.findIndex((file) => file.id === state.activeFileId);
        if (index < 0) index = 0;
        const next = Math.max(0, Math.min(state.files.length - 1, index + delta));
        const file = state.files[next];
        if (!file) return;
        setActiveFile(file.id);
        const entry = rowCache.get(file.id);
        if (entry) {
            entry.row.scrollIntoView({ block: "nearest" });
            try { entry.row.focus({ preventScroll: true }); } catch (error) { /* older browsers */ }
        }
    }

    function rowMetaText(file) {
        const totalBytes = fileTotalBytes(file);
        const doneBytes = fileBytesSent(file);
        let text = typeLabel(file.mimeType) + " · " + TransferFormat.bytes(totalBytes, "unknown size");
        if (isActiveStatus(file.status) && totalBytes > 0) {
            const saving = file.status === "SAVING" || file.status === "COMMITTING" ||
                file.phase === "SAVING" || file.phase === "COMMITTING";
            let percent = Math.min(100, Math.round((doneBytes / totalBytes) * 100));
            if (saving && percent >= 100) percent = 99;
            text = typeLabel(file.mimeType) + " · " + (saving ? statusLabel(file.status, file.phase) + " · " : "") +
                percent + "% · " + TransferFormat.bytes(doneBytes) + " / " + TransferFormat.bytes(totalBytes);
            if (!saving) {
                if (Number(file.speedBps) > 0) text += " · " + TransferFormat.perSecond(file.speedBps);
                if (Number(file.etaSeconds) > 0) text += " · ETA " + TransferFormat.eta(file.etaSeconds);
                else if (doneBytes < totalBytes) text += " · ETA Calculating...";
            }
        } else if (file.status === "FAILED") {
            text += " · Failed" + (file.error ? " · " + file.error : "");
        } else if (file.shared && file.pcSent && !file.phoneSent) {
            text += " · Sent to PC";
        }
        return text;
    }

    function buildProgressBlock() {
        const progressWrap = document.createElement("div");
        progressWrap.className = "file-progress-wrap";
        progressWrap.setAttribute("role", "progressbar");
        const progress = document.createElement("div");
        progress.className = "file-progress";
        const fill = document.createElement("div");
        progress.appendChild(fill);
        const progressMeta = document.createElement("div");
        progressMeta.className = "file-progress-meta";
        const readout = document.createElement("span");
        readout.className = "file-progress-readout";
        const pct = document.createElement("span");
        pct.className = "file-progress-pct tabular";
        progressMeta.append(readout, pct);
        progressWrap.append(progress, progressMeta);
        return { progressWrap, progress, fill, readout, pct };
    }

    function buildRow(file) {
        const row = document.createElement("li");
        row.className = "file-row";
        row.dataset.fileId = file.id;
        row.tabIndex = -1;
        row.addEventListener("click", (event) => {
            if (event.target instanceof Element && event.target.closest("button, input, a, label, .row-menu")) return;
            setActiveFile(file.id);
        });
        row.addEventListener("dblclick", (event) => {
            if (event.target instanceof Element && event.target.closest("button, input, a, label, .row-menu")) return;
            const current = state.files.find((item) => item.id === row.dataset.fileId);
            if (!current) return;
            // Double-click saves only. Preview is always an explicit action.
            downloadFiles([current]);
        });
        row.addEventListener("focus", () => setActiveFile(row.dataset.fileId));

        const check = document.createElement("input");
        check.type = "checkbox";
        check.className = "checkbox";
        check.setAttribute("aria-label", "Select " + (file.fileName || "file"));
        check.addEventListener("click", (event) => event.stopPropagation());
        check.addEventListener("change", () => {
            if (check.checked) state.selected.add(file.id); else state.selected.delete(file.id);
            updateBulk();
        });

        const icon = document.createElement("span");
        icon.className = "file-icon";
        icon.setAttribute("aria-hidden", "true");

        const info = document.createElement("div");
        info.className = "file-info";
        const name = document.createElement("span");
        name.className = "file-name";
        const meta = document.createElement("span");
        meta.className = "file-meta";
        info.append(name, meta);
        const progressBlock = buildProgressBlock();
        info.appendChild(progressBlock.progressWrap);

        const badge = document.createElement("span");
        badge.className = "badge";

        const actions = document.createElement("div");
        actions.className = "row-actions";
        actions.addEventListener("click", (event) => event.stopPropagation());

        const playBtn = document.createElement("button");
        playBtn.type = "button";
        playBtn.className = "micro-btn press";
        playBtn.textContent = "Preview";
        playBtn.title = "Preview in the browser without downloading";
        playBtn.addEventListener("click", () => {
            const current = state.files.find((item) => item.id === row.dataset.fileId);
            if (current) openPlayer(current);
        });

        const retryBtn = document.createElement("button");
        retryBtn.type = "button";
        retryBtn.className = "micro-btn press";
        retryBtn.textContent = "Retry";
        retryBtn.title = "Resume this transfer";
        retryBtn.hidden = true;
        retryBtn.addEventListener("click", () => {
            const current = state.files.find((item) => item.id === row.dataset.fileId);
            if (!current) return;
            if (current.incoming) retryIncomingUpload(current); else downloadFiles([current]);
        });

        const downloadBtn = document.createElement("button");
        downloadBtn.type = "button";
        downloadBtn.className = "micro-btn press";
        downloadBtn.textContent = "Download";
        downloadBtn.title = "Save to this PC";
        downloadBtn.addEventListener("click", () => {
            const current = state.files.find((item) => item.id === row.dataset.fileId);
            if (current) downloadFiles([current]);
        });

        const cancelBtn = document.createElement("button");
        cancelBtn.type = "button";
        cancelBtn.className = "micro-btn press";
        cancelBtn.textContent = "Cancel";
        cancelBtn.title = "Cancel this download";
        cancelBtn.hidden = true;
        cancelBtn.addEventListener("click", () => {
            const current = state.files.find((item) => item.id === row.dataset.fileId);
            if (current) cancelDownload(current);
        });

        const moreWrap = document.createElement("div");
        moreWrap.className = "more-wrap";
        const moreBtn = document.createElement("button");
        moreBtn.type = "button";
        moreBtn.className = "micro-btn press";
        moreBtn.textContent = "···";
        moreBtn.title = "More actions";
        moreBtn.setAttribute("aria-label", "More actions for " + (file.fileName || "file"));
        moreBtn.setAttribute("aria-haspopup", "menu");
        moreBtn.setAttribute("aria-expanded", "false");
        const menu = document.createElement("div");
        menu.className = "row-menu";
        menu.setAttribute("role", "menu");
        menu.hidden = true;

        const menuPlay = document.createElement("button");
        menuPlay.type = "button"; menuPlay.setAttribute("role", "menuitem"); menuPlay.textContent = "Preview";
        menuPlay.addEventListener("click", () => {
            closeRowMenus();
            const current = state.files.find((item) => item.id === row.dataset.fileId);
            if (current) openPlayer(current);
        });
        const menuCopy = document.createElement("button");
        menuCopy.type = "button"; menuCopy.setAttribute("role", "menuitem"); menuCopy.textContent = "Copy file name";
        menuCopy.addEventListener("click", () => {
            closeRowMenus();
            const current = state.files.find((item) => item.id === row.dataset.fileId);
            copyTextToPc((current && current.fileName) || "file", "File name copied.");
        });
        const menuDismiss = document.createElement("button");
        menuDismiss.type = "button"; menuDismiss.setAttribute("role", "menuitem"); menuDismiss.textContent = "Dismiss from queue";
        menuDismiss.addEventListener("click", () => {
            closeRowMenus();
            const current = state.files.find((item) => item.id === row.dataset.fileId);
            if (current) dismissFile(current);
        });
        menu.append(menuPlay, menuCopy, menuDismiss);
        moreBtn.addEventListener("click", (event) => {
            event.stopPropagation();
            const open = menu.hidden;
            closeRowMenus();
            menu.hidden = !open;
            moreBtn.setAttribute("aria-expanded", String(open));
        });
        moreWrap.append(moreBtn, menu);
        actions.append(playBtn, retryBtn, cancelBtn, downloadBtn, moreWrap);

        row.append(check, icon, info, badge, actions);
        return {
            row, check, icon, name, meta, badge, playBtn, retryBtn, cancelBtn, menuPlay, checkRef: check,
            progressWrap: progressBlock.progressWrap,
            progress: progressBlock.progress,
            fill: progressBlock.fill,
            readout: progressBlock.readout,
            pct: progressBlock.pct
        };
    }

    function updateRow(entry, file) {
        const row = entry.row;
        const isActiveRow = state.activeFileId === file.id;
        row.classList.toggle("active", isActiveRow);
        row.hidden = !matchesFilter(file);
        entry.check.checked = state.selected.has(file.id);
        entry.icon.textContent = fileTypeGlyph(file);
        const title = file.fileName || "file";
        if (entry.name.textContent !== title) { entry.name.textContent = title; entry.name.title = title; }
        const metaText = rowMetaText(file);
        if (entry.meta.textContent !== metaText) entry.meta.textContent = metaText;
        updateProgressWidget(entry, file);
        const label = statusLabel(file.status, file.phase);
        if (entry.badge.textContent !== label) entry.badge.textContent = label;
        entry.badge.className = "badge " + statusClass(file.status);
        entry.playBtn.hidden = !isVideoLike(file);
        entry.menuPlay.hidden = !isVideoLike(file);
        entry.retryBtn.hidden = file.status !== "FAILED";
        entry.cancelBtn.hidden = !(isActiveStatus(file.status) && !file.incoming);
        entry.cancelBtn.disabled = file.status === "SAVING" || file.status === "COMMITTING";

        const previous = state.prevStatus[file.id];
        if (previous !== undefined && isCompletedStatus(file.status) && !isCompletedStatus(previous)) {
            row.classList.remove("pop");
            void row.offsetWidth;
            row.classList.add("pop");
            setTimeout(() => row.classList.remove("pop"), 560);
        }
        state.prevStatus[file.id] = file.status;
    }

    function closeRowMenus() {
        rowCache.forEach((entry) => {
            if (entry.row.querySelector(".row-menu")) {
                entry.row.querySelector(".row-menu").hidden = true;
                const btn = entry.row.querySelector(".more-wrap > button");
                if (btn) btn.setAttribute("aria-expanded", "false");
            }
        });
    }

    function renderFiles() {
        const visibleIds = [];
        state.files.forEach((file) => {
            let entry = rowCache.get(file.id);
            if (!entry) {
                entry = buildRow(file);
                rowCache.set(file.id, entry);
                fileList.appendChild(entry.row);
            }
            updateRow(entry, file);
            if (!entry.row.hidden) visibleIds.push(file.id);
        });
        visibleIds.forEach((id) => {
            const entry = rowCache.get(id);
            if (entry) fileList.appendChild(entry.row);
        });
        Array.from(rowCache.keys()).forEach((id) => {
            if (!state.files.some((file) => file.id === id)) {
                const entry = rowCache.get(id);
                rowCache.delete(id);
                const row = entry.row;
                if (prefersReduced()) { row.remove(); return; }
                row.classList.add("collapsing");
                setTimeout(() => row.remove(), 240);
            }
        });

        if (state.activeFileId && !state.files.some((file) => file.id === state.activeFileId)) {
            state.activeFileId = null;
        }
        if (!state.activeFileId && state.files.length) {
            const first = state.files.find(matchesFilter) || state.files[0];
            state.activeFileId = first.id;
            rowCache.forEach((entry, id) => entry.row.classList.toggle("active", id === state.activeFileId));
        }

        if (state.playingId && !state.files.some((file) => file.id === state.playingId)) {
            closePlayer(false);
        }

        const total = state.files.length;
        const shown = state.files.filter(matchesFilter).length;
        emptyState.hidden = shown > 0;
        fileList.hidden = shown === 0;
        if (shown === 0) {
            if (total === 0) {
                emptyTitle.textContent = "No files yet";
                emptyText.textContent = "Open any app on your phone, tap Share and choose Kineto. Files appear here instantly.";
            } else {
                emptyTitle.textContent = "No " + state.filter + " files";
                emptyText.textContent = "Switch the filter to All to see every file in the queue.";
            }
        }
    }

    function updateToolbar() {
        const total = state.files.length;
        fileCount.textContent = total + (total === 1 ? " file" : " files");
        downloadAllBtn.disabled = state.downloading || total === 0;
        downloadAllBtn.textContent = total ? "Download all (" + total + ")" : "Download all";
        clearQueueBtn.disabled = state.downloading || total === 0;
        const completed = state.files.filter((file) => isCompletedStatus(file.status));
        clearFinishedBtn.disabled = state.downloading || completed.length === 0;
        clearFinishedBtn.textContent = completed.length ? "Clear Finished (" + completed.length + ")" : "Clear Finished";
        clearFinishedInlineBtn.disabled = state.downloading || completed.length === 0;
    }

    function updateBulk() {
        const count = state.selected.size;
        bulkBar.hidden = count === 0 || !hasAccess() || state.tab !== "files";
        bulkCount.textContent = count + " selected";
        bulkDownloadBtn.disabled = state.downloading || count === 0;
        bulkRemoveBtn.disabled = state.downloading || count === 0;
    }

    function updateQueueDot() {
        const active = state.files.some((file) => isActiveStatus(file.status));
        queueDot.hidden = !active;
    }

    function isVideoLike(file) {
        const mime = String((file && (file.mimeType || file.type)) || "").trim().toLowerCase();
        if (mime.startsWith("video/")) return true;
        const name = String((file && (file.fileName || file.name)) || "").trim().toLowerCase();
        const dot = name.lastIndexOf(".");
        const ext = dot >= 0 ? name.slice(dot + 1) : "";
        return VIDEO_TYPES.indexOf(ext) >= 0;
    }

    function transferDirection(file) {
        if (file.incoming) return "PC → Phone";
        if (file.shared) return "Shared";
        return "Phone → PC";
    }

    function retryIncomingUpload(file) {
        const rows = Array.from(state.uploadTasks.values());
        const task = rows.find((entry) => entry.row && entry.row.retry && entry.row.isFailed &&
            entry.row.fileName === (file.fileName || "") &&
            Number(entry.row.fileSize) === Number(fileTotalBytes(file)));
        if (task && task.row && task.row.retry) {
            task.row.retry();
        } else {
            toast("Choose the file again, or press Retry in the upload list.", "");
        }
    }

    function renderActiveTransfers() {
        const items = state.files.filter((file) =>
            isActiveStatus(file.status) || file.status === "FAILED" || isCompletedStatus(file.status)
        );
        const sig = items.map((file) => [
            file.id, file.status, file.phase || "", fileBytesSent(file), Math.round(Number(file.speedBps) || 0),
            Math.round(Number(file.etaSeconds) || 0), file.error || ""
        ].join(":")).join("|");
        activeTransferPanel.hidden = items.length === 0;
        if (sig === state.activeTransferSig) return;
        state.activeTransferSig = sig;
        activeTransferList.textContent = "";
        if (!items.length) return;
        activeTransferSummary.textContent = items.length + (items.length === 1 ? " active" : " active");
        items.slice(0, 4).forEach((file) => {
            const li = document.createElement("li");
            li.className = "queue-row";
            const info = document.createElement("div");
            info.className = "file-info";
            const name = document.createElement("span");
            name.className = "file-name";
            name.textContent = file.fileName || "file";
            const meta = document.createElement("span");
            meta.className = "file-meta";
            const total = fileTotalBytes(file);
            const done = fileBytesSent(file);
            const saving = file.status === "SAVING" || file.status === "COMMITTING" ||
                file.phase === "SAVING" || file.phase === "COMMITTING";
            let pct = total > 0 ? Math.min(100, Math.round((done / total) * 100)) : 0;
            if (saving && pct >= 100) pct = 99;
            if (file.status === "FAILED") {
                meta.textContent = transferDirection(file) + " · Failed · " +
                    TransferFormat.bytes(done) + " / " + TransferFormat.bytes(total, "unknown size") +
                    (file.error ? " · " + file.error : "");
            } else if (isCompletedStatus(file.status)) {
                meta.textContent = transferDirection(file) + " · Done";
            } else if (saving) {
                meta.textContent = transferDirection(file) + " · " + statusLabel(file.status, file.phase) +
                    " · " + TransferFormat.bytes(done) + " / " + TransferFormat.bytes(total, "unknown size");
            } else {
                let text = transferDirection(file) + " · " + pct + "% · " +
                    TransferFormat.bytes(done) + " / " + TransferFormat.bytes(total, "unknown size");
                if (Number(file.speedBps) > 0) text += " · " + TransferFormat.perSecond(file.speedBps);
                if (Number(file.etaSeconds) > 0) text += " · ETA " + TransferFormat.eta(file.etaSeconds);
                meta.textContent = text;
            }
            info.append(name, meta);
            const side = document.createElement("div");
            side.className = "queue-side";
            const badge = document.createElement("span");
            badge.className = "badge " + statusClass(file.status);
            badge.textContent = statusLabel(file.status, file.phase);
            side.appendChild(badge);
            if (isActiveStatus(file.status) && !file.incoming) {
                const cancel = document.createElement("button");
                cancel.type = "button";
                cancel.className = "btn tiny press";
                cancel.textContent = "Cancel";
                cancel.title = "Cancel this download";
                cancel.addEventListener("click", () => cancelDownload(file));
                side.appendChild(cancel);
            }
            if (file.status === "FAILED") {
                const retry = document.createElement("button");
                retry.type = "button";
                retry.className = "btn tiny press";
                retry.textContent = "Retry";
                retry.addEventListener("click", () => {
                    if (file.incoming) retryIncomingUpload(file); else downloadFiles([file]);
                });
                side.appendChild(retry);
            }
            li.append(info, side);
            activeTransferList.appendChild(li);
        });
        if (items.length > 4) {
            const more = document.createElement("li");
            more.className = "hint";
            more.textContent = "+" + (items.length - 4) + " more";
            activeTransferList.appendChild(more);
        }
    }

    function renderAll() {
        renderFiles();
        renderQueue();
        renderActiveTransfers();
        updateToolbar();
        updateBulk();
        updateQueueDot();
    }

    /* ---------------- queue tab ---------------- */

    function queueMetaText(file) {
        const totalBytes = fileTotalBytes(file);
        const doneBytes = fileBytesSent(file);
        let text = typeLabel(file.mimeType) + " · " + TransferFormat.bytes(totalBytes, "unknown size");
        if (isActiveStatus(file.status) && totalBytes > 0) {
            const saving = file.status === "SAVING" || file.status === "COMMITTING" ||
                file.phase === "SAVING" || file.phase === "COMMITTING";
            let percent = Math.min(100, Math.round((doneBytes / totalBytes) * 100));
            if (saving && percent >= 100) percent = 99;
            text += " · " + percent + "% · " + TransferFormat.bytes(doneBytes) + " / " + TransferFormat.bytes(totalBytes);
            if (saving) text += " · " + statusLabel(file.status, file.phase);
            else {
                if (Number(file.speedBps) > 0) text += " · " + TransferFormat.perSecond(file.speedBps);
                if (Number(file.etaSeconds) > 0) text += " · ETA " + TransferFormat.eta(file.etaSeconds);
                else if (doneBytes < totalBytes) text += " · ETA Calculating...";
            }
        } else if (file.status === "FAILED") {
            text += " · Failed at " + TransferFormat.bytes(doneBytes, "0 B") +
                (totalBytes > 0 ? " / " + TransferFormat.bytes(totalBytes) : "") +
                (file.error ? " · " + file.error : "");
        } else {
            text += " · " + statusLabel(file.status, file.phase);
        }
        return text;
    }

    function buildQueueRow(file) {
        const row = document.createElement("li");
        row.className = "queue-row";
        row.dataset.fileId = file.id;
        const icon = document.createElement("span");
        icon.className = "file-icon";
        icon.setAttribute("aria-hidden", "true");
        const info = document.createElement("div");
        info.className = "file-info";
        const name = document.createElement("span");
        name.className = "file-name";
        const meta = document.createElement("span");
        meta.className = "file-meta";
        const progressBlock = buildProgressBlock();
        info.append(name, meta, progressBlock.progressWrap);
        const side = document.createElement("div");
        side.className = "queue-side";
        const badge = document.createElement("span");
        badge.className = "badge";
        const dl = document.createElement("button");
        dl.type = "button";
        dl.className = "btn tiny press";
        dl.textContent = "Download";
        dl.addEventListener("click", () => {
            const current = state.files.find((item) => item.id === row.dataset.fileId);
            if (!current) return;
            if (current.incoming) retryIncomingUpload(current); else downloadFiles([current]);
        });
        const cancel = document.createElement("button");
        cancel.type = "button";
        cancel.className = "btn tiny press";
        cancel.textContent = "Cancel";
        cancel.title = "Cancel this download";
        cancel.hidden = true;
        cancel.addEventListener("click", () => {
            const current = state.files.find((item) => item.id === row.dataset.fileId);
            if (current) cancelDownload(current);
        });
        side.append(badge, cancel, dl);
        row.append(icon, info, side);
        return {
            row, icon, name, meta, badge, dl, cancel,
            progressWrap: progressBlock.progressWrap,
            progress: progressBlock.progress,
            fill: progressBlock.fill,
            readout: progressBlock.readout,
            pct: progressBlock.pct
        };
    }

    function updateQueueRow(entry, file) {
        entry.row.dataset.fileId = file.id;
        entry.icon.textContent = fileTypeGlyph(file);
        const title = file.fileName || "file";
        if (entry.name.textContent !== title) {
            entry.name.textContent = title;
            entry.name.title = title;
        }
        const metaText = queueMetaText(file);
        if (entry.meta.textContent !== metaText) entry.meta.textContent = metaText;
        updateProgressWidget(entry, file);
        const label = statusLabel(file.status, file.phase);
        if (entry.badge.textContent !== label)         entry.badge.textContent = label;
        entry.badge.className = "badge " + statusClass(file.status);
        const cancellable = isActiveStatus(file.status) && !file.incoming;
        entry.cancel.hidden = !cancellable;
        entry.cancel.disabled = file.status === "SAVING" || file.status === "COMMITTING";
        entry.dl.hidden = !(isCompletedStatus(file.status) || file.status === "FAILED");
        entry.dl.textContent = file.status === "FAILED" ? (file.incoming ? "Resume" : "Retry") : "Download";
    }

    function placeQueueRows(list, entries) {
        entries.forEach((entry, index) => {
            const current = list.children[index] || null;
            if (current !== entry.row) list.insertBefore(entry.row, current);
        });
        while (list.children.length > entries.length) {
            list.lastElementChild.remove();
        }
    }

    function renderQueue() {
        const active = state.files.filter((file) => !isCompletedStatus(file.status));
        const completed = state.files.filter((file) => isCompletedStatus(file.status));
        const totalSpeed = active.reduce((sum, file) => sum + (Number(file.speedBps) || 0), 0);
        queueActiveCount.textContent = String(active.length);
        queueSpeed.textContent = TransferFormat.perSecond(totalSpeed);
        queueCompletedCount.textContent = String(completed.length);
        activeCount.textContent = String(active.length);
        completedCount.textContent = String(completed.length);
        activeEmpty.hidden = active.length > 0;
        activeList.hidden = active.length === 0;
        doneEmpty.hidden = completed.length > 0;
        doneList.hidden = completed.length === 0;

        const sig = active.concat(completed).map((file) =>
            file.id + ":" + file.status + ":" + fileBytesSent(file) + ":" +
            Math.round(Number(file.speedBps) || 0) + ":" + Math.round(Number(file.etaSeconds) || 0)
        ).join("|");
        if (sig === state.queueSig) return;
        state.queueSig = sig;
        const keepIds = new Set(state.files.map((file) => file.id));
        Array.from(queueRowCache.keys()).forEach((id) => {
            if (!keepIds.has(id)) {
                const entry = queueRowCache.get(id);
                entry.row.remove();
                queueRowCache.delete(id);
            }
        });
        const activeEntries = active.map((file) => {
            let entry = queueRowCache.get(file.id);
            if (!entry) {
                entry = buildQueueRow(file);
                queueRowCache.set(file.id, entry);
            }
            updateQueueRow(entry, file);
            return entry;
        });
        const doneEntries = completed.map((file) => {
            let entry = queueRowCache.get(file.id);
            if (!entry) {
                entry = buildQueueRow(file);
                queueRowCache.set(file.id, entry);
            }
            updateQueueRow(entry, file);
            return entry;
        });
        placeQueueRows(activeList, activeEntries);
        placeQueueRows(doneList, doneEntries);
    }
    /* ---------------- media player, PiP and playback ---------------- */

    function streamUrl(file) {
        let url = "/api/stream?id=" + encodeURIComponent(file.id);
        return url + "&" + clientQuery();
    }

    function playbackKeyFor(file) {
        if (!file) return "";
        const name = String(file.fileName || file.name || "").trim().toLowerCase();
        const size = Number(file.sizeBytes != null ? file.sizeBytes : (file.size || 0)) || 0;
        if (name) return name + "|" + Math.max(0, Math.round(size));
        return file.id ? "id|" + file.id : "";
    }

    function loadPlaybackMap() {
        try {
            const raw = JSON.parse(localStorage.getItem(PLAYBACK_KEY) || "{}");
            return raw && typeof raw === "object" && !Array.isArray(raw) ? raw : {};
        } catch (error) { return {}; }
    }

    function savePlaybackMap() {
        if (state.scratchIncognito) return;
        try { localStorage.setItem(PLAYBACK_KEY, JSON.stringify(state.playback)); } catch (error) { /* private mode */ }
    }

    function pickPlaybackEntry(localEntry, serverEntry) {
        const local = localEntry && localEntry.positionMs ? localEntry : null;
        const remote = serverEntry && serverEntry.positionMs ? serverEntry : null;
        if (!local) return remote;
        if (!remote) return local;
        return Number(remote.updatedAt || 0) > Number(local.updatedAt || 0) ? remote : local;
    }

    async function fetchServerPlayback(key, id) {
        try {
            const query = "id=" + encodeURIComponent(id || "") + "&key=" + encodeURIComponent(key || "");
            const response = await fetch("/api/playback?" + query, {
                headers: clientHeaders(), credentials: "same-origin", cache: "no-store"
            });
            if (!response.ok) return null;
            const data = await response.json();
            return data && data.hasPosition ? data : null;
        } catch (error) { return null; }
    }

    function syncPlaybackToServer(body, keepalive) {
        if (!hasAccess() || state.scratchIncognito) return;
        try {
            fetch("/api/playback", {
                method: "POST",
                headers: clientHeaders({ "Content-Type": "application/json" }),
                credentials: "same-origin",
                body: JSON.stringify(body),
                keepalive: !!keepalive
            }).catch(() => {});
        } catch (error) { /* offline: local copy is kept */ }
    }

    function persistPlayback(clear) {
        const media = state.player;
        const file = state.playerFile;
        if (!media || !file) return;
        const key = state.playerKey || playbackKeyFor(file);
        if (!key) return;
        const durationMs = Math.round((Number(media.duration) || 0) * 1000);
        const positionMs = Math.round((Number(media.currentTime) || 0) * 1000);
        if (!Number.isFinite(positionMs) || positionMs < 0) return;
        const finished = !!clear || media.ended || positionMs < PLAYBACK_MIN_MS ||
            (durationMs > 0 && positionMs >= durationMs * PLAYBACK_FINISH_RATIO);
        if (finished) {
            delete state.playback[key];
            savePlaybackMap();
            syncPlaybackToServer({ id: file.id, key: key, positionMs: 0, durationMs: durationMs }, true);
            return;
        }
        state.playback[key] = { positionMs: positionMs, durationMs: durationMs, updatedAt: Date.now() };
        savePlaybackMap();
        syncPlaybackToServer({ id: file.id, key: key, positionMs: positionMs, durationMs: durationMs }, false);
    }

    function onPlayerTimeUpdate() {
        const media = state.player;
        if (!media) return;
        updatePipTime();
        const now = Date.now();
        if (now - state.playerLastSyncAt >= PLAYBACK_SYNC_INTERVAL_MS) {
            state.playerLastSyncAt = now;
            persistPlayback(false);
        }
    }

    function updatePipTime() {
        const media = state.player;
        if (!media) { pipTime.textContent = "0:00"; return; }
        pipTime.textContent = formatClock(media.currentTime) + " / " + formatClock(media.duration || 0);
    }

    function hideResumePill() { if (resumePill) resumePill.hidden = true; }

    function showResumePill(positionMs) {
        if (!resumePill) return;
        resumePill.textContent = "Resumed at " + formatClock(positionMs / 1000) + " — Restart";
        resumePill.hidden = false;
    }

    function clearPlayerNotice() {
        if (state.playerNoticeTimer) { clearTimeout(state.playerNoticeTimer); state.playerNoticeTimer = null; }
        if (playerStatus) playerStatus.hidden = true;
    }

    function showPlayerNotice(message) {
        if (!playerStatus || !playerStatusText) return;
        playerStatusText.textContent = message;
        playerStatus.hidden = false;
        if (playerDownloadBtn) playerDownloadBtn.hidden = !state.playerFile;
    }

    function schedulePlayerNotice(message) {
        if (state.playerNoticeTimer) return;
        state.playerNoticeTimer = setTimeout(() => {
            state.playerNoticeTimer = null;
            showPlayerNotice(message);
        }, 7000);
    }

    function clearPlayerRetryTimer() {
        if (state.playerRetryTimer) {
            clearTimeout(state.playerRetryTimer);
            state.playerRetryTimer = null;
        }
    }

    // Reopens only the preview stream. Preview never triggers a download or save.
    function retryPlayerStream(automatic) {
        const media = state.player;
        const file = state.playerFile;
        if (!media || !file) return;
        clearPlayerRetryTimer();
        if (!automatic) state.playerRetries = 0;
        if (state.playerRetries >= PLAYER_MAX_AUTO_RETRIES) {
            showPlayerNotice("Could not resume the stream. Press Retry to stream again, or Download to save the file.");
            return;
        }
        state.playerRetries += 1;
        state.playerBuffering = true;
        const resumeAt = Number(media.currentTime) || 0;
        showPlayerNotice("Buffering... retrying stream" + (automatic ? " (" + state.playerRetries + ")" : "") + ". Preview does not download the file.");
        try { media.pause(); } catch (error) { /* already paused */ }
        const applyResume = () => {
            if (state.player !== media) return;
            if (resumeAt > 0.5) { try { media.currentTime = resumeAt; } catch (error) { /* ignore */ } }
            media.play().catch(() => {});
        };
        media.addEventListener("loadedmetadata", applyResume, { once: true });
        media.src = streamUrl(file) + "&retry=" + state.playerRetries + "&t=" + Date.now();
        try { media.load(); } catch (error) { /* ignore */ }
    }

    function schedulePlayerRetry(message) {
        if (!state.player) return;
        showPlayerNotice(message || "Buffering...");
        if (state.playerRetryTimer) return;
        state.playerRetryTimer = setTimeout(() => {
            state.playerRetryTimer = null;
            if (state.player) retryPlayerStream(true);
        }, PLAYER_RETRY_DELAY_MS);
    }

    function closePlayer(persist) {
        clearPlayerNotice();
        clearPlayerRetryTimer();
        state.playerRetries = 0;
        state.playerBuffering = false;
        const media = state.player;
        if (media && state.playerFile && persist !== false) persistPlayback(false);
        state.player = null;
        state.playerFile = null;
        state.playerKey = "";
        state.playerLastSyncAt = 0;
        state.playingId = null;
        state.pip = false;
        hideResumePill();
        if (media) {
            try { media.pause(); } catch (error) { /* already gone */ }
            media.removeAttribute("src");
            media.src = "";
            try { media.load(); } catch (error) { /* already gone */ }
            media.remove();
        }
        playerSlot.textContent = "";
        playerName.textContent = "";
        pipTitle.textContent = "";
        pipTime.textContent = "0:00";
        playerLayer.classList.remove("pip");
        playerLayer.hidden = true;
    }

    function minimizePlayer() {
        if (!state.player || playerLayer.hidden) return;
        state.pip = true;
        playerLayer.classList.add("pip");
        updatePipTime();
    }

    function restorePlayer() {
        if (!state.player) return;
        state.pip = false;
        playerLayer.classList.remove("pip");
        playerLayer.hidden = false;
    }

    function togglePlay() {
        const media = state.player;
        if (!media) return;
        if (media.paused) media.play().catch(() => {}); else media.pause();
    }

    function openPlayer(file) {
        const kind = mediaKind(file);
        if (!kind) {
            toast("This file has no browser preview. Use Download to save it on this PC.", "");
            return;
        }
        if (kind === "video" && !canBrowserPreview(file)) {
            toast("This video format cannot preview in the browser. Download it and open it in a desktop player.", "");
            return;
        }
        closePlayer(true);

        const key = playbackKeyFor(file);
        const localEntry = state.playback[key] || null;
        const media = document.createElement(kind);
        media.controls = true;
        media.autoplay = true;
        media.playsInline = true;
        media.preload = "metadata";
        media.src = streamUrl(file);
        const clearNoticeTimer = () => {
            if (state.player !== media) return;
            clearPlayerNotice();
            clearPlayerRetryTimer();
            state.playerRetries = 0;
            state.playerBuffering = false;
        };
        const stallNotice = () => {
            if (state.player !== media) return;
            schedulePlayerRetry("Buffering...");
        };
        let seekTimer = null;
        const clearSeekTimer = () => {
            if (seekTimer) { clearTimeout(seekTimer); seekTimer = null; }
        };
        const seekNotice = () => {
            if (state.player !== media) return;
            showPlayerNotice("Seeking... buffering the new position.");
            clearSeekTimer();
            seekTimer = setTimeout(() => {
                seekTimer = null;
                if (state.player === media) schedulePlayerRetry("Still buffering after the seek...");
            }, 4000);
        };
        media.addEventListener("error", () => {
            if (state.player !== media) return;
            const code = media.error && media.error.code;
            const message = code === 4
                ? "The stream stalled or the video index is not readable yet."
                : "The stream cannot play yet.";
            if (state.playerRetries < PLAYER_MAX_AUTO_RETRIES) {
                clearPlayerRetryTimer();
                showPlayerNotice(message + " Retrying stream...");
                state.playerRetryTimer = setTimeout(() => {
                    state.playerRetryTimer = null;
                    if (state.player === media) retryPlayerStream(true);
                }, PLAYER_RETRY_DELAY_MS);
            } else {
                clearPlayerRetryTimer();
                showPlayerNotice(message + " Press Retry to stream again, or Download to save the file.");
            }
        });
        media.addEventListener("waiting", stallNotice);
        media.addEventListener("stalled", stallNotice);
        media.addEventListener("seeking", seekNotice);
        ["canplay", "playing", "loadeddata", "seeked"].forEach((name) => media.addEventListener(name, () => {
            clearSeekTimer();
            clearNoticeTimer();
        }));
        media.addEventListener("timeupdate", onPlayerTimeUpdate);
        media.addEventListener("loadedmetadata", updatePipTime);
        media.addEventListener("durationchange", updatePipTime);
        media.addEventListener("pause", () => { if (state.player === media) persistPlayback(false); });
        media.addEventListener("ended", () => { if (state.player === media) persistPlayback(true); });

        playerSlot.appendChild(media);
        const title = file.fileName || "file";
        playerName.textContent = title;
        playerName.title = title;
        pipTitle.textContent = title;
        pipTitle.title = title;
        state.player = media;
        state.playingId = file.id;
        state.playerFile = file;
        state.playerKey = key;
        state.playerLastSyncAt = Date.now();
        state.playerRetries = 0;
        state.playerBuffering = false;
        clearPlayerRetryTimer();
        state.pip = false;
        playerLayer.classList.remove("pip");
        playerLayer.hidden = false;
        hideResumePill();
        updatePipTime();
        schedulePlayerRetry("Buffering...");

        fetchServerPlayback(key, file.id).then((serverEntry) => {
            if (state.player !== media) return;
            const entry = pickPlaybackEntry(localEntry, serverEntry);
            if (!entry || !entry.positionMs) return;
            const savedMs = Number(entry.positionMs) || 0;
            const applyResume = () => {
                if (state.player !== media) return;
                const durationMs = Math.round((Number(media.duration) || 0) * 1000) || Number(entry.durationMs || 0);
                const atMs = Math.max(0, savedMs);
                const canResume = atMs >= PLAYBACK_MIN_MS && (durationMs <= 0 || atMs < durationMs * PLAYBACK_FINISH_RATIO);
                if (!canResume) { hideResumePill(); return; }
                try { media.currentTime = atMs / 1000; } catch (error) { return; }
                showResumePill(atMs);
                if (media.paused) media.play().catch(() => {});
            };
            if (media.readyState >= 1) applyResume();
            else media.addEventListener("loadedmetadata", applyResume, { once: true });
        });
    }

    function openActivePlayer() {
        const file = activeFile();
        if (!file) return;
        if (!mediaKind(file)) { toast("This file has no preview. Press Enter to download it.", ""); return; }
        openPlayer(file);
    }

    function saveActiveFile() {
        const file = activeFile();
        // Incoming items are PC -> Phone uploads; pressing Enter/Download must never
        // open a browser save dialog for them.
        if (!file || file.incoming) return;
        downloadFiles([file]);
    }

    /* ---------------- clipboard ---------------- */

    function clipAge(at) {
        if (!at) return "just now";
        const seconds = Math.max(0, Math.round((Date.now() - at) / 1000));
        if (seconds < 45) return "just now";
        const minutes = Math.max(1, Math.round(seconds / 60));
        if (minutes < 60) return minutes + " min ago";
        const hours = Math.round(minutes / 60);
        if (hours < 24) return hours + (hours === 1 ? " hour ago" : " hours ago");
        const days = Math.round(hours / 24);
        return days + (days === 1 ? " day ago" : " days ago");
    }

    function loadRecentClipboard() {
        try {
            const raw = JSON.parse(localStorage.getItem(CLIP_RECENT_KEY) || "[]");
            return Array.isArray(raw) ? raw.filter((item) => item && typeof item.text === "string") : [];
        } catch (error) { return []; }
    }

    function saveRecentClipboard() {
        if (state.scratchIncognito) return;
        try { localStorage.setItem(CLIP_RECENT_KEY, JSON.stringify(state.clipboardRecent.slice(0, 8))); } catch (error) { /* private mode */ }
    }

    function addRecentClipboard(text, source) {
        const value = String(text || "").trim();
        if (!value) return;
        const existing = state.clipboardRecent.filter((item) => item.text !== value);
        existing.unshift({ text: value, source: source || "PC", at: Date.now() });
        state.clipboardRecent = existing.slice(0, 8);
        saveRecentClipboard();
        renderRecentClipboard();
    }

    function renderRecentClipboard() {
        const items = state.clipboardRecent;
        clipboardRecentList.textContent = "";
        clipboardRecentList.hidden = items.length === 0;
        clipboardRecentEmpty.hidden = items.length > 0;
        items.forEach((item) => {
            const li = document.createElement("li");
            li.className = "recent-row";
            const body = document.createElement("div");
            body.className = "recent-text";
            const snippet = document.createElement("span");
            snippet.className = "recent-snippet";
            snippet.textContent = item.text;
            snippet.title = item.text;
            const age = document.createElement("span");
            age.className = "recent-age";
            age.textContent = (item.source === "PHONE" ? "From phone · " : "From PC · ") + clipAge(item.at);
            body.append(snippet, age);
            const copy = document.createElement("button");
            copy.type = "button"; copy.className = "micro-btn press"; copy.textContent = "Copy";
            copy.addEventListener("click", () => copyTextToPc(item.text, "Copied. Paste it where you need it."));
            const use = document.createElement("button");
            use.type = "button"; use.className = "micro-btn press"; use.textContent = "Use";
            use.title = "Put this text in the clipboard box";
            use.addEventListener("click", () => {
                setClipboardValue(item.text);
                state.clipboardDirty = true;
                updateClipboardStatus();
                clipboardInput.focus();
            });
            li.append(body, copy, use);
            clipboardRecentList.appendChild(li);
        });
    }

    function setClipboardValue(value) {
        clipboardInput.value = value;
        if (drawerClipboardInput.value !== value) drawerClipboardInput.value = value;
    }

    function clipboardLinkInfo() {
        const url = normalizeLink(clipboardInput.value);
        return { url: url, downloadable: url ? isDownloadableLink(url) : false };
    }

    function updateClipboardLinks() {
        const info = clipboardLinkInfo();
        clipboardLinkActions.hidden = !info.url;
        clipboardSaveLinkBtn.hidden = !info.downloadable;
        clipboardLinkNote.textContent = info.url ? (info.downloadable ? "Direct file link detected." : "Link detected.") : "";
    }

    function updateClipboardStatus() {
        const hasText = !!clipboardInput.value.trim();
        let label = "Ready";
        if (hasText && state.clipboardSource === "PC") label = "Copied to Phone clipboard · " + clipAge(state.clipboardAt);
        else if (hasText && state.clipboardSource === "PHONE") label = "From Phone · " + clipAge(state.clipboardAt);
        else if (hasText) label = "Ready to send";
        clipboardStatus.textContent = label;
        updateClipboardLinks();
        if (document.activeElement !== drawerClipboardInput && drawerClipboardInput.value !== clipboardInput.value) {
            drawerClipboardInput.value = clipboardInput.value;
        }
    }

    function resetClipboard() {
        setClipboardValue("");
        state.clipboardAt = 0;
        state.clipboardVersion = -1;
        state.clipboardSource = "NONE";
        state.clipboardDirty = false;
        updateClipboardStatus();
    }

    function applyClipboard(data) {
        const text = String((data && data.text) || "");
        const version = Number((data && data.version) || 0);
        const source = (data && data.source) || "NONE";
        const at = Number((data && data.updatedAt) || 0);
        const grew = version !== state.clipboardVersion;
        const focused = document.activeElement === clipboardInput || document.activeElement === drawerClipboardInput;
        state.clipboardVersion = version;
        state.clipboardSource = source;
        state.clipboardAt = at;
        if (grew && text && !focused) {
            setClipboardValue(text);
            state.clipboardDirty = false;
        }
        updateClipboardStatus();
        return { grew, text, source };
    }

    async function fetchClipboard(force) {
        if (!hasAccess() || !state.clipboardSync) return;
        try {
            const response = await fetch("/api/clipboard", {
                headers: clientHeaders(), credentials: "same-origin", cache: "no-store"
            });
            if (response.status === 401) {
                requirePin("Your session ended. Enter the PIN from the app.");
                return;
            }
            if (response.status === 403) {
                // Keep the phone/server 403 contract, but stop polling /api/clipboard
                // until /api/auth/status reports that sync is allowed again.
                state.clipboardSync = false;
                clipboardCard.hidden = true;
                return;
            }
            if (!response.ok) return;
            state.clipboardSync = true;
            clipboardCard.hidden = false;
            const data = await response.json();
            const before = state.clipboardVersion;
            const result = applyClipboard(data);
            if (force && result.text && document.activeElement !== clipboardInput && document.activeElement !== drawerClipboardInput) {
                setClipboardValue(result.text);
                state.clipboardDirty = false;
                updateClipboardStatus();
            }
            if (before >= 0 && result.grew && result.source === "PHONE" && result.text) {
                addRecentClipboard(result.text, "PHONE");
                const isLink = !!normalizeLink(result.text);
                toast(isLink ? "New link from your phone. Open it or Save it here." : "New text from your phone. Press Copy to use it.", "ok");
            }
        } catch (error) { /* polling shows connection state */ }
    }

    async function copyTextToPc(value, okMessage) {
        try {
            if (navigator.clipboard && window.isSecureContext) {
                await navigator.clipboard.writeText(value);
            } else {
                const area = document.createElement("textarea");
                area.value = value;
                area.setAttribute("readonly", "");
                area.style.position = "fixed";
                area.style.left = "-9999px";
                document.body.appendChild(area);
                area.select();
                document.execCommand("copy");
                area.remove();
            }
            toast(okMessage, "ok");
        } catch (error) {
            toast("Could not copy. Select the text and press Ctrl+C.", "error");
        }
    }

    function copyClipboard() {
        const value = clipboardInput.value;
        if (!value) { toast("There is no text to copy.", "error"); return; }
        copyTextToPc(value, "Copied. Paste it where you need it.");
        addRecentClipboard(value, "PC");
    }

    async function readPcClipboard() {
        try {
            if (navigator.clipboard && navigator.clipboard.readText) {
                const value = await navigator.clipboard.readText();
                if (value && value.trim()) return value;
            }
        } catch (error) { /* plain HTTP falls back to the text box */ }
        return "";
    }

    async function sendClipboard() {
        if (!state.clipboardSync) {
            toast("Clipboard sync is off on the phone. Turn it on in Settings.", "error");
            return;
        }
        let value = clipboardInput.value.trim();
        if (!state.clipboardDirty) {
            const fromClipboard = (await readPcClipboard()).trim();
            if (fromClipboard) {
                value = fromClipboard;
                setClipboardValue(value);
                state.clipboardDirty = false;
                updateClipboardStatus();
            }
        }
        if (!value) { toast("Copy something on your PC or type text in the box first.", "error"); return; }
        clipboardSendBtn.disabled = true;
        drawerClipboardSendBtn.disabled = true;
        try {
            const response = await fetch("/api/clipboard", {
                method: "POST",
                headers: clientHeaders({ "Content-Type": "application/json" }),
                credentials: "same-origin",
                body: JSON.stringify({ text: value })
            });
            if (response.status === 401) { requirePin("Your session ended. Enter the PIN from the app."); return; }
            if (response.status === 403) {
                state.clipboardSync = false;
                clipboardCard.hidden = true;
                toast("Clipboard sync is off on the phone. Turn it on in Settings.", "error");
                return;
            }
            if (response.status === 413) { toast("That text is too long for the phone.", "error"); return; }
            if (!response.ok) throw new Error("HTTP " + response.status);
            applyClipboard(await response.json());
            state.clipboardDirty = false;
            clipboardStatus.textContent = "Copied to Phone clipboard · just now";
            addRecentClipboard(value, "PC");
            const isLink = !!normalizeLink(value);
            toast(isLink ? "Link sent to your phone." : "Text sent to your phone clipboard.", "ok");
        } catch (error) {
            toast("Could not send the text: " + error.message, "error");
        } finally {
            clipboardSendBtn.disabled = false;
            drawerClipboardSendBtn.disabled = false;
        }
    }

    function openClipboardLink() {
        const url = normalizeLink(clipboardInput.value);
        if (!url) { toast("There is no link to open.", "error"); return; }
        window.open(url, "_blank", "noopener");
    }

    function fileNameFromLink(url) {
        try {
            const parsed = new URL(url);
            const segment = decodeURIComponent(parsed.pathname.split("/").pop() || "");
            return segment || "download";
        } catch (error) { return "download"; }
    }

    async function saveClipboardLink() {
        const url = normalizeLink(clipboardInput.value);
        if (!url) return;
        const fallbackName = fileNameFromLink(url);
        clipboardSaveLinkBtn.disabled = true;
        try {
            let blob = null;
            let name = fallbackName;
            try {
                const response = await fetch(url, { mode: "cors", credentials: "omit" });
                if (!response.ok) throw new Error("HTTP " + response.status);
                const disposition = response.headers.get("Content-Disposition") || "";
                const match = /filename\*?=(?:UTF-8'')?"?([^";]+)"?/i.exec(disposition);
                if (match && match[1]) name = decodeURIComponent(match[1].trim());
                if (!/\.[a-z0-9]{1,8}$/i.test(name)) {
                    const type = (response.headers.get("Content-Type") || "").split(";")[0].trim().toLowerCase();
                    const extMap = {
                        "image/png": "png", "image/jpeg": "jpg", "image/gif": "gif",
                        "image/webp": "webp", "image/svg+xml": "svg", "application/pdf": "pdf",
                        "video/mp4": "mp4", "audio/mpeg": "mp3", "text/plain": "txt"
                    };
                    if (extMap[type]) name += "." + extMap[type];
                }
                blob = await response.blob();
            } catch (error) { blob = null; }
            if (blob) {
                const objectUrl = URL.createObjectURL(blob);
                const anchor = document.createElement("a");
                anchor.href = objectUrl;
                anchor.download = name || "download";
                document.body.appendChild(anchor);
                anchor.click();
                anchor.remove();
                setTimeout(() => URL.revokeObjectURL(objectUrl), 4000);
                toast("Saving " + (name || "file") + " to this PC.", "ok");
            } else {
                const anchor = document.createElement("a");
                anchor.href = url;
                anchor.download = fallbackName;
                anchor.rel = "noopener";
                anchor.target = "_blank";
                document.body.appendChild(anchor);
                anchor.click();
                anchor.remove();
                toast("Opened the link in a new tab so the browser can save it.", "");
            }
        } catch (error) {
            toast("Could not save the link: " + error.message, "error");
        } finally {
            clipboardSaveLinkBtn.disabled = false;
        }
    }

    async function clearClipboard() {
        if (!state.clipboardSync) {
            toast("Clipboard sync is off on the phone. Turn it on in Settings.", "error");
            return;
        }
        try {
            const response = await fetch("/api/clipboard/clear", {
                method: "POST", headers: clientHeaders(), credentials: "same-origin"
            });
            if (response.status === 401) { requirePin("Your session ended. Enter the PIN from the app."); return; }
            if (response.status === 403) {
                state.clipboardSync = false;
                clipboardCard.hidden = true;
                toast("Clipboard sync is off on the phone. Turn it on in Settings.", "error");
                return;
            }
            if (!response.ok) throw new Error("HTTP " + response.status);
        } catch (error) {
            toast("Could not clear the clipboard: " + error.message, "error");
            return;
        }
        resetClipboard();
        toast("Clipboard cleared", "ok");
    }

    /* ---------------- scratchpad ---------------- */

    function wordCount(text) {
        const trimmed = String(text || "").trim();
        if (!trimmed) return 0;
        return trimmed.split(/\s+/).length;
    }

    function wordLabel(count) {
        return count + (count === 1 ? " word" : " words");
    }

    function setScratchValue(value) {
        scratchpadInput.value = value;
        if (drawerScratchpadInput.value !== value) drawerScratchpadInput.value = value;
    }

    function resetScratchpad() {
        if (state.scratchTimer) { clearTimeout(state.scratchTimer); state.scratchTimer = null; }
        setScratchValue("");
        state.scratchVersion = -1;
        state.scratchAt = 0;
        state.scratchSource = "NONE";
        state.scratchIncognito = false;
        state.scratchDirty = false;
        updateScratchpadStatus();
    }

    function updateScratchpadStatus() {
        const text = scratchpadInput.value;
        const hasText = !!text.trim();
        const words = wordLabel(wordCount(text));
        let label = "Empty";
        if (state.scratchIncognito) label = hasText ? "Incognito · not saved" : "Incognito";
        else if (state.scratchDirty) label = "Saving…";
        else if (hasText && state.scratchSource === "PC") label = "On PC · " + clipAge(state.scratchAt);
        else if (hasText && state.scratchSource === "PHONE") label = "On phone · " + clipAge(state.scratchAt);
        else if (hasText) label = "Synced";
        scratchStatus.textContent = label;
        scratchWordCount.textContent = words;
        if (drawerScratchStatus) drawerScratchStatus.textContent = label;
        if (drawerScratchWordCount) drawerScratchWordCount.textContent = words;
        scratchpadInput.placeholder = state.scratchIncognito
            ? "Incognito mode is on: notes stay in memory only"
            : "Notes and links shared live between phone and PC";
        scratchMeta.textContent = state.scratchIncognito
            ? "Incognito is on. The scratchpad is not saved and clears when Incognito turns off."
            : "Changes sync live with the Scratchpad on your phone.";
        if (document.activeElement !== drawerScratchpadInput && drawerScratchpadInput.value !== scratchpadInput.value) {
            drawerScratchpadInput.value = scratchpadInput.value;
        }
    }

    function clearWebPrivateData(announce) {
        try {
            localStorage.removeItem(CLIP_RECENT_KEY);
            localStorage.removeItem(HISTORY_DOWNLOADED_KEY);
            localStorage.removeItem(PLAYBACK_KEY);
            localStorage.removeItem(SAVED_NAMES_KEY);
        } catch (error) { /* private mode */ }
        state.clipboardRecent = [];
        renderRecentClipboard();
        state.history = [];
        state.historyDownloaded = new Set();
        state.savedNames = new Set();
        if (state.historyOpen) renderHistory();
        state.playback = {};
        state.autoSaveQueue.length = 0;
        resetClipboard();
        state.incognitoCleared = true;
        if (announce) toast("Incognito mode: history, recents and clipboard cleared.", "ok");
    }

    function applyScratchpad(data, fromPush) {
        const text = String((data && data.text) || "");
        const version = Number((data && data.version) || 0);
        const source = (data && data.source) || "NONE";
        const at = Number((data && data.updatedAt) || 0);
        const incognito = !!(data && data.incognito);
        const changed = version !== state.scratchVersion;
        const focused = document.activeElement === scratchpadInput || document.activeElement === drawerScratchpadInput;
        const localAt = Number(state.scratchAt || 0);
        const newer = at > 0 ? at > localAt : changed;
        const wasIncognito = state.scratchIncognito;
        state.scratchIncognito = incognito;
        if (!incognito) state.incognitoCleared = false;
        if (incognito && !wasIncognito) clearWebPrivateData(true);

        if (fromPush) {
            state.scratchVersion = version;
            state.scratchAt = at;
            state.scratchSource = source;
            if (!focused && text !== scratchpadInput.value) setScratchValue(text);
            state.scratchDirty = false;
            updateScratchpadStatus();
            return { changed, text, source, incognito };
        }
        if (!changed) {
            updateScratchpadStatus();
            return { changed: false, text, source, incognito };
        }
        const wipedByIncognito = incognito && text === "";
        if (wipedByIncognito) {
            state.scratchVersion = version;
            state.scratchAt = at;
            state.scratchSource = source;
            if (state.scratchTimer) { clearTimeout(state.scratchTimer); state.scratchTimer = null; }
            setScratchValue("");
            state.scratchDirty = false;
        } else if (focused || state.scratchDirty) {
            updateScratchpadStatus();
            return { changed: false, text, source, incognito };
        } else if (newer) {
            state.scratchVersion = version;
            state.scratchAt = at;
            state.scratchSource = source;
            setScratchValue(text);
        } else {
            updateScratchpadStatus();
            return { changed: false, text, source, incognito };
        }
        updateScratchpadStatus();
        return { changed: true, text, source, incognito };
    }

    async function fetchScratchpad(force) {
        if (!hasAccess()) return;
        try {
            const response = await fetch("/api/scratchpad", {
                headers: clientHeaders(), credentials: "same-origin", cache: "no-store"
            });
            if (!response.ok) return;
            const data = await response.json();
            const before = state.scratchVersion;
            const result = applyScratchpad(data, false);
            const focused = document.activeElement === scratchpadInput || document.activeElement === drawerScratchpadInput;
            if (force && result.text && !focused && !state.scratchDirty) {
                setScratchValue(result.text);
                updateScratchpadStatus();
            }
            if (before >= 0 && result.changed && result.source === "PHONE" && result.text) {
                toast("Scratchpad updated from your phone.", "ok");
            }
        } catch (error) { /* polling shows connection state */ }
    }

    async function pushScratchpad() {
        state.scratchTimer = null;
        if (!hasAccess()) return;
        const value = scratchpadInput.value;
        try {
            const response = await fetch("/api/scratchpad", {
                method: "POST",
                headers: clientHeaders({ "Content-Type": "application/json" }),
                credentials: "same-origin",
                body: JSON.stringify({ text: value })
            });
            if (response.status === 401) { requirePin("Your session ended. Enter the PIN from the app."); return; }
            if (response.status === 404) return;
            if (response.status === 413) { toast("That scratchpad note is too long.", "error"); return; }
            if (!response.ok) throw new Error("HTTP " + response.status);
            applyScratchpad(await response.json(), true);
        } catch (error) {
            state.scratchDirty = true;
        }
    }

    function onScratchpadInput() {
        state.scratchDirty = true;
        updateScratchpadStatus();
        if (state.scratchTimer) clearTimeout(state.scratchTimer);
        state.scratchTimer = setTimeout(pushScratchpad, 350);
    }

    function copyScratchpad() {
        const value = scratchpadInput.value;
        if (!value) { toast("Scratchpad is empty.", "error"); return; }
        copyTextToPc(value, "Scratchpad copied. Paste it where you need it.");
    }

    async function clearScratchpad() {
        if (state.scratchTimer) { clearTimeout(state.scratchTimer); state.scratchTimer = null; }
        state.scratchDirty = false;
        setScratchValue("");
        updateScratchpadStatus();
        try {
            const response = await fetch("/api/scratchpad", {
                method: "POST",
                headers: clientHeaders({ "Content-Type": "application/json" }),
                credentials: "same-origin",
                body: JSON.stringify({ clear: true })
            });
            if (response.status === 401) { requirePin("Your session ended. Enter the PIN from the app."); return; }
            if (response.status === 404) { toast("Scratchpad cleared on this page.", "ok"); return; }
            if (!response.ok) throw new Error("HTTP " + response.status);
            applyScratchpad(await response.json(), true);
            toast("Scratchpad cleared", "ok");
        } catch (error) {
            toast("Cleared here, but could not sync: " + error.message, "error");
        }
    }

    /* ---------------- 48-hour history ---------------- */

    function loadDownloadedHistory() {
        try {
            const raw = JSON.parse(localStorage.getItem(HISTORY_DOWNLOADED_KEY) || "[]");
            return new Set(Array.isArray(raw) ? raw : []);
        } catch (error) { return new Set(); }
    }

    function saveDownloadedHistory() {
        if (state.incognito || state.scratchIncognito) return;
        try { localStorage.setItem(HISTORY_DOWNLOADED_KEY, JSON.stringify(Array.from(state.historyDownloaded))); } catch (error) { /* private mode */ }
    }

    function markHistoryDownloaded(id) {
        // Incognito blocks all download-history writes, both on disk and in memory.
        if (!id || state.incognito || state.scratchIncognito || state.historyDownloaded.has(id)) return;
        state.historyDownloaded.add(id);
        saveDownloadedHistory();
        if (state.historyOpen) renderHistory();
    }

    function openHistory() {
        state.historyOpen = true;
        historyModal.hidden = false;
        fetchHistory();
    }

    function closeHistory() {
        state.historyOpen = false;
        historyModal.hidden = true;
    }

    function setHistoryFilter(filter) {
        state.historyFilter = (filter === "sent" || filter === "received") ? filter : "all";
        historyTabs.forEach((tab) => tab.setAttribute("aria-pressed", tab.dataset.hfilter === state.historyFilter ? "true" : "false"));
        renderHistory();
    }

    async function fetchHistory() {
        if (!hasAccess()) return;
        try {
            const response = await fetch("/api/history", {
                headers: clientHeaders(), credentials: "same-origin", cache: "no-store"
            });
            if (response.status === 401) { requirePin("Your session ended. Enter the PIN from the app."); return; }
            if (!response.ok) return;
            const data = await response.json();
            state.history = Array.isArray(data.items) ? data.items : [];
            if (state.historyOpen) renderHistory();
        } catch (error) { /* polling shows connection state */ }
    }

    function historyAge(at) {
        const millis = Number(at) || 0;
        if (!millis) return "";
        const date = new Date(millis);
        const month = String(date.getMonth() + 1).padStart(2, "0");
        const day = String(date.getDate()).padStart(2, "0");
        const hour = String(date.getHours()).padStart(2, "0");
        const minute = String(date.getMinutes()).padStart(2, "0");
        return month + "-" + day + " " + hour + ":" + minute;
    }

    function renderHistory() {
        const filter = state.historyFilter;
        const items = state.history.filter((entry) => {
            if (filter === "sent") return entry.direction === "SENT";
            if (filter === "received") return entry.direction === "RECEIVED";
            return true;
        });
        const count = items.length;
        historyCount.textContent = "· " + count + (count === 1 ? " item" : " items");
        historyEmpty.hidden = count > 0;
        historyList.hidden = count === 0;
        historyEmpty.textContent = state.history.length ? "No transfers in this view." : "No transfers in the last 48 hours.";
        historyList.textContent = "";
        items.forEach((entry) => historyList.appendChild(renderHistoryRow(entry)));
    }

    function renderHistoryRow(entry) {
        const row = document.createElement("li");
        row.className = "history-row";
        const info = document.createElement("div");
        info.className = "history-info";
        const name = document.createElement("span");
        name.className = "history-name";
        name.textContent = entry.name || "file";
        name.title = entry.name || "file";
        const meta = document.createElement("span");
        meta.className = "history-meta";
        const direction = entry.direction === "RECEIVED" ? "Received" : "Sent";
        const rawTransport = entry.transport || "";
        const transport = rawTransport && rawTransport.toLowerCase().endsWith("browser") ? "Browser" : (rawTransport || "Browser");
        meta.textContent = direction + " · " + transport + " · " + TransferFormat.bytes(entry.sizeBytes) + " · " + historyAge(entry.at);
        info.append(name, meta);
        const side = document.createElement("div");
        side.className = "history-side";
        const downloaded = state.historyDownloaded.has(entry.id);
        const available = !!entry.available;
        const status = document.createElement("span");
        status.className = "history-status" + (downloaded ? "" : " phone");
        status.textContent = downloaded ? "Downloaded" : (available ? "On phone only" : "Missing");
        side.appendChild(status);
        const actions = document.createElement("div");
        actions.className = "history-actions";
        const download = document.createElement("button");
        download.type = "button"; download.className = "btn tiny primary press"; download.textContent = "Download";
        download.disabled = !available;
        download.addEventListener("click", () => downloadHistoryEntry(entry));
        const copyName = document.createElement("button");
        copyName.type = "button"; copyName.className = "btn tiny press"; copyName.textContent = "Copy name";
        copyName.addEventListener("click", () => copyTextToPc(entry.name || "file", "File name copied."));
        const copyHash = document.createElement("button");
        copyHash.type = "button"; copyHash.className = "btn tiny press"; copyHash.textContent = "Copy hash";
        copyHash.disabled = !available;
        copyHash.addEventListener("click", () => copyHistoryHash(entry));
        const resend = document.createElement("button");
        resend.type = "button"; resend.className = "btn tiny press"; resend.textContent = "Re-send";
        resend.disabled = !available;
        resend.addEventListener("click", () => resendHistoryEntry(entry));
        const remove = document.createElement("button");
        remove.type = "button"; remove.className = "btn ghost tiny press"; remove.textContent = "Clear";
        remove.addEventListener("click", () => clearHistoryEntry(entry));
        actions.append(download, copyName, copyHash, resend, remove);
        side.appendChild(actions);
        row.append(info, side);
        return row;
    }

    async function verifyHistoryDownload(entry) {
        const url = "/api/history/download/" + encodeURIComponent(entry.id) + "?" + clientQuery();
        const controller = new AbortController();
        const timer = setTimeout(() => controller.abort(), 10000);
        try {
            const response = await fetch(url, {
                method: "HEAD", headers: clientHeaders(), credentials: "same-origin",
                cache: "no-store", signal: controller.signal
            });
            if (response.status === 401) {
                requirePin("Your session ended. Enter the PIN from the app.");
                return false;
            }
            if (response.status === 404) { toast("This file is no longer on the phone.", "error"); return false; }
            if (!response.ok) {
                toast("Could not save " + (entry.name || "file") + " (HTTP " + response.status + ")", "error");
                return false;
            }
            return true;
        } catch (error) {
            const reason = error && error.name === "AbortError"
                ? "The phone did not answer in time."
                : ((error && error.message) || "Network error");
            toast("Save failed: " + reason, "error");
            return false;
        } finally {
            clearTimeout(timer);
        }
    }

    async function downloadHistoryEntry(entry) {
        if (!entry.available) { toast("This file is no longer on the phone.", "error"); return; }
        const valid = await verifyHistoryDownload(entry);
        if (!valid || !hasAccess()) return;
        const chosenName = await resolveDownloadName(entry.name || "download", false);
        if (!chosenName || !hasAccess()) return;
        const anchor = document.createElement("a");
        anchor.href = "/api/history/download/" + encodeURIComponent(entry.id) + "?" + clientQuery();
        anchor.download = chosenName;
        anchor.rel = "noopener";
        document.body.appendChild(anchor);
        anchor.click();
        anchor.remove();
        rememberSavedName(chosenName);
        markHistoryDownloaded(entry.id);
        toast("Saving " + chosenName + " to this PC.", "ok");
    }

    async function copyHistoryHash(entry) {
        try {
            const response = await fetch("/api/history/hash?id=" + encodeURIComponent(entry.id), {
                headers: clientHeaders(), credentials: "same-origin", cache: "no-store"
            });
            if (response.status === 401) { requirePin("Your session ended. Enter the PIN from the app."); return; }
            if (!response.ok) { toast("Could not read the checksum. The file may be missing.", "error"); return; }
            const data = await response.json();
            if (!data.hash) { toast("Could not read the checksum.", "error"); return; }
            copyTextToPc(data.hash, "SHA-256 copied.");
        } catch (error) {
            toast("Could not read the checksum: " + error.message, "error");
        }
    }

    async function resendHistoryEntry(entry) {
        try {
            const response = await fetch("/api/history/resend", {
                method: "POST",
                headers: clientHeaders({ "Content-Type": "application/json" }),
                credentials: "same-origin",
                body: JSON.stringify({ id: entry.id })
            });
            if (response.status === 401) { requirePin("Your session ended. Enter the PIN from the app."); return; }
            if (!response.ok) { const text = await response.text(); toast(text || "Could not re-send this file.", "error"); return; }
            toast("Added back to Received files.", "ok");
            await fetchFiles(true);
        } catch (error) {
            toast("Could not re-send this file: " + error.message, "error");
        }
    }

    async function clearHistoryEntry(entry) {
        try {
            const response = await fetch("/api/history/remove", {
                method: "POST",
                headers: clientHeaders({ "Content-Type": "application/json" }),
                credentials: "same-origin",
                body: JSON.stringify({ id: entry.id })
            });
            if (response.status === 401) { requirePin("Your session ended. Enter the PIN from the app."); return; }
            if (!response.ok) throw new Error("HTTP " + response.status);
            state.history = state.history.filter((item) => item.id !== entry.id);
            renderHistory();
        } catch (error) {
            toast("Could not clear this entry: " + error.message, "error");
        }
    }
    /* ---------------- downloads ---------------- */

    function loadSavedNames() {
        try {
            const raw = JSON.parse(localStorage.getItem(SAVED_NAMES_KEY) || "[]");
            return new Set(Array.isArray(raw) ? raw.map((name) => String(name).toLowerCase()).filter(Boolean) : []);
        } catch (error) { return new Set(); }
    }

    function saveSavedNames() {
        if (state.incognito || state.scratchIncognito) return;
        try {
            const names = Array.from(state.savedNames).slice(-2000);
            localStorage.setItem(SAVED_NAMES_KEY, JSON.stringify(names));
        } catch (error) { /* private mode */ }
    }

    function rememberSavedName(name) {
        const key = String(name || "").trim().toLowerCase();
        if (!key) return;
        state.savedNames.add(key);
        if (!state.incognito && !state.scratchIncognito) saveSavedNames();
    }

    function splitFileName(name) {
        const raw = String(name || "download");
        const dot = raw.lastIndexOf(".");
        if (dot <= 0 || dot >= raw.length - 1) return { base: raw, ext: "" };
        return { base: raw.slice(0, dot), ext: raw.slice(dot) };
    }

    function pcAutoRename(name) {
        const parts = splitFileName(name);
        let index = 1;
        let candidate = parts.base + " (" + index + ")" + parts.ext;
        while (state.savedNames.has(candidate.toLowerCase())) {
            index++;
            candidate = parts.base + " (" + index + ")" + parts.ext;
        }
        return candidate;
    }

    function finishDuplicatePrompt(choice) {
        const pending = state.duplicatePrompt;
        if (!pending) return;
        state.duplicatePrompt = null;
        if (state.duplicateTimer) { clearTimeout(state.duplicateTimer); state.duplicateTimer = null; }
        duplicateModal.hidden = true;
        pending.resolve(choice);
    }

    function askPcDuplicate(name) {
        return new Promise((resolve) => {
            if (state.duplicatePrompt) finishDuplicatePrompt("auto");
            state.duplicatePrompt = { resolve: resolve, name: name };
            duplicateText.textContent = "\"" + name + "\" was already saved from this browser. " +
                "Choose Skip, Auto-rename or Overwrite. With no answer it is saved with a new name.";
            duplicateModal.hidden = false;
            duplicateSkipBtn.focus();
            state.duplicateTimer = setTimeout(() => finishDuplicatePrompt("auto"), DUPLICATE_PROMPT_TTL_MS);
        });
    }

    function resolveDownloadName(fileName, autoDuplicate) {
        const original = String(fileName || "download");
        if (!state.savedNames.has(original.toLowerCase())) return Promise.resolve(original);
        if (autoDuplicate) return Promise.resolve(pcAutoRename(original));
        return askPcDuplicate(original).then((choice) => {
            if (choice === "skip") return null;
            if (choice === "overwrite") return original;
            return pcAutoRename(original);
        });
    }

    function downloadUrl(file) {
        return "/api/download/" + encodeURIComponent(file.id) + "?" + clientQuery();
    }

    async function verifyDownload(file) {
        if (!file || file.incoming) return false;
        const controller = new AbortController();
        const timer = setTimeout(() => controller.abort(), 10000);
        try {
            const response = await fetch(downloadUrl(file), {
                method: "HEAD", headers: clientHeaders(), credentials: "same-origin",
                cache: "no-store", signal: controller.signal
            });
            if (response.status === 401) { requirePin("Your session ended. Enter the PIN from the app."); return false; }
            if (response.status === 404) { toast("This file is no longer on the phone.", "error"); return false; }
            if (!response.ok) { toast("Could not save " + file.fileName + " (HTTP " + response.status + ")", "error"); return false; }
            // A whole-file HEAD must be OK with byte ranges advertised; partial Range
            // responses are validated separately by the server's 206/416 handling.
            const acceptRanges = String(response.headers.get("Accept-Ranges") || "").toLowerCase();
            if (acceptRanges && acceptRanges !== "bytes") {
                toast("Could not save " + file.fileName + " (range resume unavailable)", "error");
                return false;
            }
            return true;
        } catch (error) {
            const reason = error && error.name === "AbortError"
                ? "The phone did not answer in time."
                : ((error && error.message) || "Network error");
            toast("Save failed: " + reason, "error");
            return false;
        } finally {
            clearTimeout(timer);
        }
    }

    function startDownload(file, fileName) {
        if (!file || file.incoming) return;
        const anchor = document.createElement("a");
        anchor.href = downloadUrl(file);
        anchor.download = fileName || file.fileName || "download";
        anchor.rel = "noopener";
        document.body.appendChild(anchor);
        anchor.click();
        anchor.remove();
    }

    // The browser download manager streams straight to disk with Range resume. It sends
    // the session cookie, so no custom header is needed and large files never sit in RAM.
    async function downloadFiles(list, options) {
        // PC -> Phone uploads are incoming=true. Never run them through the browser
        // download path (<a download> / save dialog), including Download all, auto-save
        // and keyboard shortcuts.
        const targets = (Array.isArray(list) ? list : []).filter((file) => file && !file.incoming);
        if (state.downloading || !targets.length) return;
        const autoDuplicate = !!(options && options.autoDuplicate);
        state.downloading = true;
        updateToolbar();
        updateBulk();
        let started = 0, failed = 0, skipped = 0;
        try {
            for (const file of targets) {
                if (!hasAccess()) break;
                const valid = await verifyDownload(file);
                if (!valid) {
                    if (hasAccess()) failed++;
                    else break;
                    continue;
                }
                const chosenName = await resolveDownloadName(file.fileName || "download", autoDuplicate);
                if (!chosenName) {
                    skipped++;
                    continue;
                }
                if (!hasAccess()) break;
                startDownload(file, chosenName);
                rememberSavedName(chosenName);
                markHistoryDownloaded(file.id);
                started++;
                await new Promise((resolve) => setTimeout(resolve, 300));
            }
        } finally {
            if (hasAccess()) {
                if (failed) toast("Started " + started + " of " + targets.length + " · " + failed + " failed", "error");
                else if (skipped && started === 0) toast("Download skipped.", "");
                else toast("Started " + started + (started === 1 ? " download" : " downloads") +
                    (skipped ? " · " + skipped + " skipped" : ""), "ok");
                if (started > 1) toast("Allow multiple downloads if your browser asks.", "");
                state.selected.clear();
            }
            state.downloading = false;
            updateToolbar();
            updateBulk();
        }
        if (hasAccess()) {
            await fetchFiles(true);
            if (state.historyOpen) fetchHistory();
        }
        pumpAutoSave();
    }

    // Cancels only this active download on the phone. Preview streams are separate
    // requests and are never touched.
    async function cancelDownload(file) {
        if (!file || file.incoming || !hasAccess()) return;
        try {
            const response = await fetch("/api/cancel", {
                method: "POST",
                headers: clientHeaders({ "Content-Type": "application/json" }),
                credentials: "same-origin",
                body: JSON.stringify({ id: file.id, transferId: file.id, key: file.transferKey || "" })
            });
            if (response.status === 401) {
                requirePin("Your session ended. Enter the PIN from the app.");
                return;
            }
            if (!response.ok) {
                let message = "Could not cancel this download (HTTP " + response.status + ").";
                try {
                    const text = (await response.text()).trim();
                    if (text && text.length <= 240) message = text;
                } catch (error) { /* keep status message */ }
                toast(message, "error");
                return;
            }
            let data = null;
            try { data = await response.json(); } catch (error) { data = null; }
            if (data && data.cancelled === false) {
                toast((file.fileName || "This file") + " is not downloading now.", "");
            } else {
                toast("Cancelled " + (file.fileName || "download") + ".", "");
            }
            await fetchFiles(true);
        } catch (error) {
            toast("Could not cancel the download: " + ((error && error.message) || "network error"), "error");
        }
    }

    /* ---------------- auto-save ---------------- */

    function loadAutoSave() {
        try { return localStorage.getItem(AUTO_SAVE_KEY) === "1"; } catch (error) { return false; }
    }

    function saveAutoSave(enabled) {
        try { localStorage.setItem(AUTO_SAVE_KEY, enabled ? "1" : "0"); } catch (error) { /* private mode */ }
    }

    function updateAutoSaveUi() {
        autoSaveToggle.checked = state.autoSave;
        setAutoSave.checked = state.autoSave;
    }

    function setAutoSaveEnabled(enabled) {
        if (state.autoSave === enabled) return;
        state.autoSave = enabled;
        saveAutoSave(state.autoSave);
        if (!state.autoSave) state.autoSaveQueue.length = 0;
        updateAutoSaveUi();
        if (state.autoSave) {
            toast("Auto-save on. New files from your phone download automatically.", "ok");
            pumpAutoSave();
        }
    }

    function queueAutoSave(files) {
        const incomingOutgoingOnly = (files || []).filter((file) => file && !file.incoming);
        if (!state.autoSave || !incomingOutgoingOnly.length) return;
        incomingOutgoingOnly.forEach((file) => state.autoSaveQueue.push(file));
        pumpAutoSave();
    }

    function pumpAutoSave() {
        if (!state.autoSave || state.downloading || !state.autoSaveQueue.length) return;
        const batch = state.autoSaveQueue.splice(0);
        if (batch.length) downloadFiles(batch, { autoDuplicate: true });
    }

    /* ---------------- dismiss and clear ---------------- */

    async function removeFileOnServer(id) {
        const response = await fetch("/api/remove", {
            method: "POST",
            headers: clientHeaders({ "Content-Type": "application/json" }),
            credentials: "same-origin",
            body: JSON.stringify({ id: id })
        });
        if (response.status === 401) { requirePin("Your session ended. Enter the PIN from the app."); throw new Error("session"); }
        if (!response.ok && response.status !== 404) throw new Error("HTTP " + response.status);
    }

    async function dismissFile(file) {
        if (!file || state.downloading) return;
        closeRowMenus();
        try {
            await removeFileOnServer(file.id);
        } catch (error) {
            if (error.message !== "session") toast("Could not remove this file: " + error.message, "error");
            return;
        }
        state.files = state.files.filter((item) => item.id !== file.id);
        state.selected.delete(file.id);
        delete state.prevStatus[file.id];
        if (state.activeFileId === file.id) state.activeFileId = null;
        toast("Removed " + (file.fileName || "file") + " from the queue.", "ok");
        renderAll();
        fetchFiles(true);
    }

    async function dismissActiveFile() {
        const file = activeFile();
        if (file) await dismissFile(file);
    }

    async function removeSelected() {
        if (state.downloading || !state.selected.size) return;
        const targets = state.files.filter((file) => state.selected.has(file.id));
        if (!targets.length) return;
        state.downloading = true;
        updateBulk();
        let failed = 0;
        for (const file of targets) {
            try {
                await removeFileOnServer(file.id);
                state.selected.delete(file.id);
                delete state.prevStatus[file.id];
                state.files = state.files.filter((item) => item.id !== file.id);
                renderAll();
            } catch (error) {
                if (error.message === "session") break;
                failed++;
            }
        }
        state.downloading = false;
        toast(failed ? targets.length - failed + " removed · " + failed + " failed" : "Removed " + targets.length + (targets.length === 1 ? " file" : " files"), failed ? "error" : "ok");
        renderAll();
        await fetchFiles(true);
    }

    async function clearQueue() {
        if (!hasAccess() || state.downloading) return;
        try {
            const response = await fetch("/api/clear", {
                method: "POST", headers: clientHeaders(), credentials: "same-origin"
            });
            if (response.status === 401) { requirePin("Your session ended. Enter the PIN from the app."); return; }
            if (!response.ok) throw new Error("HTTP " + response.status);
            toast("Queue cleared", "ok");
            await fetchFiles(true);
        } catch (error) {
            toast("Could not clear the queue: " + error.message, "error");
        }
    }

    async function clearFinished() {
        if (!hasAccess() || state.downloading) return;
        const completed = state.files.filter((file) => isCompletedStatus(file.status));
        if (!completed.length) { toast("No finished files to clear.", ""); return; }
        state.downloading = true;
        updateToolbar();
        let removed = 0, failed = 0;
        for (const file of completed) {
            try {
                await removeFileOnServer(file.id);
                state.files = state.files.filter((item) => item.id !== file.id);
                state.selected.delete(file.id);
                delete state.prevStatus[file.id];
                removed++;
            } catch (error) {
                if (error.message === "session") break;
                failed++;
            }
        }
        state.downloading = false;
        toast(failed ? "Cleared " + removed + " · " + failed + " failed" : "Cleared " + removed + " finished " + (removed === 1 ? "file" : "files"), failed ? "error" : "ok");
        renderAll();
        await fetchFiles(true);
    }

    /* ---------------- uploads ---------------- */

    function addUploadRow(file) {
        uploadList.hidden = false;
        const row = document.createElement("li");
        row.className = "upload-row";

        const head = document.createElement("div");
        head.className = "upload-head";
        const name = document.createElement("span");
        name.className = "name";
        name.textContent = file.name;
        name.title = file.name;
        const stateText = document.createElement("span");
        stateText.className = "state tabular";
        stateText.textContent = "Uploading 0%";
        const actionBtn = document.createElement("button");
        actionBtn.type = "button";
        actionBtn.className = "upload-action upload-cancel press";
        actionBtn.textContent = "\u00d7";
        actionBtn.title = "Cancel upload";
        actionBtn.setAttribute("aria-label", "Cancel upload of " + file.name);
        const previewBtn = document.createElement("button");
        previewBtn.type = "button";
        previewBtn.className = "upload-action upload-preview press";
        previewBtn.textContent = "Preview";
        previewBtn.title = "Preview on the phone";
        previewBtn.setAttribute("aria-label", "Preview " + file.name + " on the phone");
        previewBtn.hidden = true;

        const progress = document.createElement("div");
        progress.className = "upload-progress";
        progress.setAttribute("role", "progressbar");
        progress.setAttribute("aria-label", "Upload progress for " + file.name);
        progress.setAttribute("aria-valuemin", "0");
        progress.setAttribute("aria-valuemax", "100");
        progress.setAttribute("aria-valuenow", "0");
        const fill = document.createElement("div");
        progress.appendChild(fill);

        head.append(name, stateText, previewBtn, actionBtn);
        row.append(head, progress);
        uploadList.appendChild(row);

        let cancelled = false;
        let finished = false;
        let failed = false;
        let cancelHandler = null;
        let retryHandler = null;
        let previewHandler = null;
        let streamSessionId = null;
        const abortHandlers = new Set();
        const runAbortHandlers = () => {
            Array.from(abortHandlers).forEach((handler) => {
                try { handler(); } catch (error) { /* already stopped */ }
            });
            abortHandlers.clear();
        };
        const stopRow = (label) => {
            if (finished || cancelled) return false;
            cancelled = true;
            actionBtn.disabled = true;
            previewBtn.disabled = true;
            previewBtn.hidden = true;
            stateText.textContent = label || "Cancelling...";
            runAbortHandlers();
            const handler = cancelHandler;
            cancelHandler = null;
            if (handler) handler();
            return true;
        };
        const control = {
            get cancelled() { return cancelled; },
            get isFailed() { return failed; },
            fileName: file.name,
            fileSize: Number(file.size) || 0,
            uploadKey: "",
            lastOffset: 0,
            onCancel(handler) {
                if (cancelled) handler();
                else cancelHandler = handler;
            },
            onAbort(handler) {
                if (cancelled) {
                    try { handler(); } catch (error) { /* already stopped */ }
                } else {
                    abortHandlers.add(handler);
                }
            },
            abort() { stopRow("Cancelled"); },
            setRetry(handler) { retryHandler = handler; },
            retry() { if (failed && !cancelled) actionBtn.click(); },
            setPreview(handler) { previewHandler = handler; },
            setPreviewBusy(busy) {
                if (cancelled || !previewHandler) return;
                previewBtn.hidden = false;
                previewBtn.disabled = !!busy;
                previewBtn.textContent = busy ? "Starting..." : "Preview";
            },
            setStreamStatus(text) {
                if (cancelled) return;
                stateText.textContent = text;
                stateText.className = "state";
            },
            streamActive(sessionId) {
                streamSessionId = sessionId;
                if (cancelled) return;
                stateText.textContent = "Previewing on the phone";
                stateText.className = "state ok";
                if (previewHandler) {
                    previewBtn.hidden = false;
                    previewBtn.disabled = true;
                    previewBtn.textContent = "Previewing";
                }
            },
            streamClosed(sessionId) {
                if (streamSessionId !== sessionId) return;
                streamSessionId = null;
                if (cancelled || !previewHandler) {
                    previewBtn.hidden = true;
                    return;
                }
                previewBtn.hidden = false;
                previewBtn.disabled = false;
                previewBtn.textContent = "Preview";
                stateText.textContent = "Preview closed";
                stateText.className = "state";
            },
            streamFailed(sessionId, message) {
                if (sessionId && streamSessionId && streamSessionId !== sessionId) return;
                streamSessionId = null;
                if (cancelled) return;
                if (previewHandler) {
                    previewBtn.hidden = false;
                    previewBtn.disabled = false;
                    previewBtn.textContent = "Preview";
                }
                if (message) {
                    stateText.textContent = message;
                    stateText.className = "state";
                }
            },
            progress(fraction, loaded, total) {
                if (finished || cancelled) return;
                const now = performance.now();
                const sent = Number(loaded) || 0;
                const size = Number(total) || Number(file.size) || 0;
                const speed = rate.add(now, sent);
                const complete = size > 0 && sent >= size;
                if (now - lastPaint < 150 && !complete) return;
                lastPaint = now;
                const value = Math.max(0, Math.min(1, Number(fraction) || 0));
                const percent = Math.round(value * 100);
                fill.style.width = (value * 100).toFixed(1) + "%";
                progress.setAttribute("aria-valuenow", String(percent));
                let text = "Uploading " + percent + "%";
                if (size > 0 && sent > 0) text += " · " + TransferFormat.bytes(sent) + " / " + TransferFormat.bytes(size);
                if (speed > 0) text += " · " + TransferFormat.perSecond(speed);
                if (size > sent) {
                    text += " · ETA " + (speed > 0
                        ? TransferFormat.eta(((size - sent) * 1000) / speed)
                        : "Calculating...");
                }
                stateText.textContent = text;
            },
            setStatus(text) { if (!finished && !cancelled) stateText.textContent = text; },
            finish(text, ok, canRetry) {
                if (finished) return;
                finished = true;
                cancelHandler = null;
                abortHandlers.clear();
                progress.hidden = true;
                stateText.textContent = text;
                stateText.className = "state " + (ok ? "ok" : "");
                failed = false;
                if (ok && !cancelled) {
                    actionBtn.className = "upload-action upload-trash press";
                    actionBtn.title = "Remove from upload list";
                    actionBtn.setAttribute("aria-label", "Remove " + (file.name || "upload") + " from upload list");
                    actionBtn.innerHTML = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 7h16"/><path d="M9 7V5.5A1.5 1.5 0 0 1 10.5 4h3A1.5 1.5 0 0 1 15 5.5V7"/><path d="M6.5 7l1 12A1.5 1.5 0 0 0 9 20.5h6a1.5 1.5 0 0 0 1.5-1.5l1-12"/><path d="M10 11v6M14 11v6"/></svg>';
                    actionBtn.disabled = false;
                    actionBtn.hidden = false;
                } else if (!cancelled && canRetry) {
                    failed = true;
                    actionBtn.className = "upload-action press";
                    actionBtn.textContent = "Retry";
                    actionBtn.title = "Resume upload";
                    actionBtn.setAttribute("aria-label", "Retry upload of " + (file.name || "upload"));
                    actionBtn.disabled = false;
                    actionBtn.hidden = false;
                } else {
                    actionBtn.hidden = true;
                }
            }
        };
        state.uploadRows.add(control);
        actionBtn.addEventListener("click", () => {
            if (failed && !cancelled) {
                const handler = retryHandler;
                if (!handler) return;
                failed = false;
                finished = false;
                cancelHandler = null;
                actionBtn.disabled = true;
                actionBtn.textContent = "…";
                progress.hidden = false;
                stateText.className = "state";
                stateText.textContent = "Resuming...";
                handler();
                return;
            }
            if (finished) {
                state.uploadRows.delete(control);
                row.remove();
                if (!uploadList.children.length) uploadList.hidden = true;
                return;
            }
            stopRow("Cancelling...");
        });
        previewBtn.addEventListener("click", () => {
            if (cancelled || previewBtn.disabled) return;
            const handler = previewHandler;
            if (!handler) return;
            try { handler(); } catch (error) {
                previewBtn.disabled = false;
                previewBtn.textContent = "Preview";
            }
        });
        const rate = createRateWindow();
        let lastPaint = 0;
        return control;
    }

    /* ---------------- copy-free preview streaming ---------------- */

    /** The PC page keeps only the user's File reference; slices are read on demand. */
    function streamChunkQueueRemove(sessionId) {
        for (let i = state.streamUploadQueue.length - 1; i >= 0; i--) {
            if (state.streamUploadQueue[i].sessionId === sessionId) {
                state.streamUploadQueue.splice(i, 1);
            }
        }
    }

    /**
     * Starts a copy-free preview session on the phone. The file bytes are never posted
     * here; the phone asks for chunks over the existing SSE channel as it plays/seeks.
     */
    async function startStreamSession(file, promptId) {
        const size = Number(file && file.size) || 0;
        if (size <= 0) {
            return { ok: false, error: "Empty files are not supported.", fatal: true };
        }
        if (!state.streamSourceId) state.streamSourceId = newStreamSourceId();
        const sourceId = state.streamSourceId;
        let url = "/api/upload/stream?" + clientQuery() +
            "&name=" + encodeURIComponent(file.name || "upload") +
            "&size=" + encodeURIComponent(String(size)) +
            "&src=" + encodeURIComponent(sourceId);
        if (file.type) url += "&mime=" + encodeURIComponent(file.type);
        if (promptId) url += "&prompt=" + encodeURIComponent(promptId);
        // The phone can ask for the first chunk before this POST's response reaches
        // the browser. Keep the session marked as starting so SSE requests for it are
        // held briefly instead of being dropped.
        state.streamStarting++;
        try {
            let response = null;
            try {
                response = await fetch(url, {
                    method: "POST",
                    headers: clientHeaders({
                        "X-Kineto-Expected-Size": String(size),
                        "X-File-Name": String(file.name || "upload"),
                        "X-Kineto-Stream-Source": sourceId
                    }),
                    credentials: "same-origin",
                    cache: "no-store"
                });
            } catch (error) {
                if (state.streamStarting <= 1) state.streamEarlyRequests.length = 0;
                return {
                    ok: false,
                    error: "Could not reach the phone: " + ((error && error.message) || "network error")
                };
            }
            if (response.status === 401) {
                if (state.streamStarting <= 1) state.streamEarlyRequests.length = 0;
                requirePin("Your session ended. Enter the PIN from the app.");
                return { ok: false, cancelled: true, sessionExpired: true };
            }
            if (!hasAccess()) {
                if (state.streamStarting <= 1) state.streamEarlyRequests.length = 0;
                return { ok: false, cancelled: true, sessionExpired: true };
            }
            let raw = "";
            try { raw = await response.text(); } catch (error) { raw = ""; }
            let data = null;
            try { data = JSON.parse(raw); } catch (error) { data = null; }
            if (!response.ok) {
                if (state.streamStarting <= 1) state.streamEarlyRequests.length = 0;
                let message = "Could not start the preview (HTTP " + response.status + ").";
                if (data && data.error) message = String(data.error);
                else {
                    const clean = raw.trim();
                    if (clean && clean.length <= 240 && clean[0] !== "{") message = clean;
                }
                return {
                    ok: false,
                    error: message,
                    fatal: response.status === 400 || response.status === 413 || response.status === 415
                };
            }
            const sessionId = data && data.id ? String(data.id) : "";
            if (!sessionId) {
                if (state.streamStarting <= 1) state.streamEarlyRequests.length = 0;
                return { ok: false, error: "Could not start the preview." };
            }
            state.streamSessions.set(sessionId, {
                sessionId: sessionId,
                file: file,
                name: file.name || "upload",
                size: size,
                mime: file.type || "",
                row: null,
                createdAt: Date.now()
            });
            flushEarlyStreamRequests(sessionId);
            return { ok: true, sessionId: sessionId };
        } finally {
            state.streamStarting = Math.max(0, state.streamStarting - 1);
        }
    }

    function flushEarlyStreamRequests(sessionId) {
        if (!state.streamEarlyRequests.length) return;
        const keep = [];
        const matched = [];
        state.streamEarlyRequests.forEach((task) => {
            if (task.sessionId === sessionId) matched.push(task);
            else keep.push(task);
        });
        state.streamEarlyRequests = keep;
        if (!matched.length) return;
        matched.forEach((task) => state.streamUploadQueue.push(task));
        pumpStreamUploads();
    }

    function handleStreamRequest(data) {
        const sessionId = String((data && data.sessionId) || "");
        const requestId = String((data && data.requestId) || "");
        const start = Number(data && data.start);
        const end = Number(data && data.end);
        const length = Number(data && data.length);
        if (!sessionId || !requestId) return;
        if (!Number.isFinite(start) || !Number.isFinite(end) || !Number.isFinite(length) ||
            start < 0 || end < start || length <= 0 || end + 1 - start !== length ||
            length > 512 * 1024) {
            return;
        }
        const task = {
            sessionId: sessionId,
            requestId: requestId,
            start: start,
            end: end,
            length: length,
            tries: 0
        };
        const session = state.streamSessions.get(sessionId);
        if (!session) {
            // The session-start response may still be in flight on the POST fetch.
            if (state.streamStarting > 0 && state.streamEarlyRequests.length < 64) {
                state.streamEarlyRequests.push(task);
            }
            return;
        }
        if (end >= session.size) return;
        state.streamUploadQueue.push(task);
        pumpStreamUploads();
    }

    function pumpStreamUploads() {
        if (state.streamActiveUploads >= 4) return;
        while (state.streamActiveUploads < 4 && state.streamUploadQueue.length) {
            const task = state.streamUploadQueue.shift();
            state.streamActiveUploads++;
            postStreamChunk(task).catch(() => {}).finally(() => {
                state.streamActiveUploads = Math.max(0, state.streamActiveUploads - 1);
                pumpStreamUploads();
            });
        }
    }

    async function postStreamChunk(task) {
        const session = state.streamSessions.get(task.sessionId);
        if (!session) return;
        const blob = session.file.slice(task.start, task.end + 1);
        if (blob.size !== task.length) {
            handleStreamClosed(task.sessionId);
            return;
        }
        const url = "/api/upload/stream/chunk?" + clientQuery() +
            "&session=" + encodeURIComponent(task.sessionId) +
            "&request=" + encodeURIComponent(task.requestId) +
            "&offset=" + encodeURIComponent(String(task.start)) +
            "&length=" + encodeURIComponent(String(task.length));
        let response = null;
        try {
            response = await fetch(url, {
                method: "POST",
                headers: clientHeaders({ "Content-Type": "application/octet-stream" }),
                credentials: "same-origin",
                cache: "no-store",
                body: blob
            });
        } catch (error) {
            scheduleStreamChunkRetry(task);
            return;
        }
        if (response.status === 401) {
            requirePin("Your session ended. Enter the PIN from the app.");
            return;
        }
        if (response.status === 410 || response.status === 404) {
            handleStreamClosed(task.sessionId);
            return;
        }
        if (response.status === 409) return;
        if (!response.ok) {
            scheduleStreamChunkRetry(task);
        }
    }

    function scheduleStreamChunkRetry(task) {
        if (task.tries >= 2) return;
        task.tries++;
        setTimeout(() => {
            if (!hasAccess() || !state.streamSessions.has(task.sessionId)) return;
            state.streamUploadQueue.push(task);
            pumpStreamUploads();
        }, 250 * task.tries);
    }

    function handleStreamClosed(sessionId) {
        const id = String(sessionId || "");
        if (!id) return;
        const session = state.streamSessions.get(id);
        state.streamSessions.delete(id);
        streamChunkQueueRemove(id);
        if (session && session.row) session.row.streamClosed(id);
    }

    /** Releases every local File reference for preview and retires this tab's source. */
    function closeAllStreamSources() {
        const sessions = Array.from(state.streamSessions.values());
        state.streamSessions.clear();
        state.streamUploadQueue.length = 0;
        state.streamEarlyRequests.length = 0;
        sessions.forEach((session) => {
            if (session && session.row) session.row.streamClosed(session.sessionId);
        });
        const sourceId = state.streamSourceId;
        if (!sourceId) return;
        const url = "/api/upload/stream/close?" + clientQuery() +
            "&src=" + encodeURIComponent(sourceId);
        try {
            if (navigator.sendBeacon) {
                navigator.sendBeacon(url, new Blob([], { type: "application/json" }));
            } else {
                fetch(url, {
                    method: "POST",
                    headers: clientHeaders(),
                    credentials: "same-origin",
                    cache: "no-store",
                    keepalive: true
                }).catch(() => {});
            }
        } catch (error) { /* best effort */ }
    }

    function isVideoFile(file) {
        return isVideoLike(file);
    }

    function uploadDelay(ms) {
        return new Promise((resolve) => {
            const entry = { id: 0, resolve: resolve };
            entry.id = setTimeout(() => {
                state.uploadTimers.delete(entry);
                resolve();
            }, ms);
            state.uploadTimers.add(entry);
        });
    }

    function hexBytes(bytes) {
        let out = "";
        for (let i = 0; i < bytes.length; i++) out += bytes[i].toString(16).padStart(2, "0");
        return out;
    }

    function fnvFingerprint(bytes, seed) {
        let hash = seed >>> 0;
        for (let i = 0; i < bytes.length; i++) {
            hash ^= bytes[i];
            hash = Math.imul(hash, 16777619) >>> 0;
        }
        return hash.toString(16).padStart(8, "0");
    }

    function hashString(value) {
        let hash = 2166136261 >>> 0;
        const text = String(value || "");
        for (let i = 0; i < text.length; i++) {
            hash ^= text.charCodeAt(i);
            hash = Math.imul(hash, 16777619) >>> 0;
        }
        return hash.toString(16).padStart(8, "0");
    }

    /** Stable sample fingerprint so same-name/same-size selections do not share resume state. */
    async function fileFingerprint(file) {
        const size = Number(file.size) || 0;
        const limit = 65536;
        let bytes = null;
        try {
            const headEnd = Math.min(size, limit);
            const tailStart = Math.max(headEnd, size - limit);
            const pieces = [file.slice(0, headEnd)];
            if (tailStart > headEnd) pieces.push(file.slice(tailStart, size));
            else if (size > headEnd) pieces.push(file.slice(headEnd, size));
            const buffer = await new Blob(pieces).arrayBuffer();
            bytes = new Uint8Array(buffer);
        } catch (error) { bytes = null; }
        if (bytes) {
            try {
                if (window.crypto && window.crypto.subtle && window.crypto.subtle.digest) {
                    const digest = await window.crypto.subtle.digest("SHA-256", bytes);
                    return hexBytes(new Uint8Array(digest));
                }
            } catch (error) { /* fall back to the fast local hash below */ }
            return fnvFingerprint(bytes, 0x811c9dc5) + fnvFingerprint(bytes, 0x9e3779b9);
        }
        return "meta-" + size.toString(16) + "-" + (Number(file.lastModified) || 0).toString(16);
    }

    async function uploadIdentityFor(file) {
        const fingerprint = await fileFingerprint(file);
        const size = Number(file.size) || 0;
        const lastModified = Number(file.lastModified) || 0;
        const rawName = String(file.name || "upload");
        const namePart = rawName.length <= 120 ? rawName : rawName.slice(0, 100) + "#" + hashString(rawName);
        const key = [clientId, size, lastModified, fingerprint, namePart].join("|").slice(0, 390);
        return { key: key, lastModified: lastModified, fingerprint: fingerprint };
    }

    async function askVideoDecision(file, row, active) {
        const controller = new AbortController();
        row.onAbort(() => { try { controller.abort(); } catch (error) { /* stopped */ } });
        try {
            if (!active()) return { cancelled: true };
            row.setStatus("Waiting for phone...");
            const response = await fetch("/api/upload/ask", {
                method: "POST",
                headers: clientHeaders({ "Content-Type": "application/json" }),
                credentials: "same-origin",
                body: JSON.stringify({ name: file.name, size: file.size, mime: file.type || "" }),
                signal: controller.signal
            });
            if (!active()) return { cancelled: true };
            if (response.status === 401) {
                requirePin("Your session ended. Enter the PIN from the app.");
                return { cancelled: true };
            }
            // Old builds had no prompt route; keep their plain-download behaviour.
            if (response.status === 404 || response.status === 405) return { id: null, mode: "download" };
            if (!response.ok) {
                let message = "The phone could not answer the video choice (HTTP " + response.status + ").";
                try {
                    const text = (await response.text()).trim();
                    if (text && text.length <= 240) message = text;
                } catch (error) { /* keep status message */ }
                toast(message, "error");
                return { error: message };
            }
            const data = await response.json();
            if (!active()) return { cancelled: true };
            if (!data || !data.id) return { id: null, mode: "download" };
            const promptId = data.id;
            const deadline = Date.now() + PROMPT_POLL_TTL_MS;
            row.setStatus("Choose Download or Play on the phone...");
            while (Date.now() < deadline) {
                if (!active()) return { cancelled: true };
                await uploadDelay(300);
                if (!active()) return { cancelled: true };
                const poll = await fetch("/api/upload/ask/" + encodeURIComponent(promptId), {
                    headers: clientHeaders(), credentials: "same-origin", cache: "no-store",
                    signal: controller.signal
                });
                if (!active()) return { cancelled: true };
                if (poll.status === 401) {
                    requirePin("Your session ended. Enter the PIN from the app.");
                    return { cancelled: true };
                }
                if (poll.status === 404) {
                    const unknown = "The video choice expired or was lost on the phone. Add the file again.";
                    toast(unknown, "error");
                    return { error: unknown };
                }
                if (!poll.ok) {
                    const message = "The phone could not check the video choice (HTTP " + poll.status + ").";
                    toast(message, "error");
                    return { error: message };
                }
                const stateNow = await poll.json();
                if (stateNow.state === "download" || stateNow.state === "stream") {
                    row.setStatus(stateNow.state === "stream" ? "Streaming to the phone..." : "Downloading to the phone...");
                    return { id: promptId, mode: stateNow.state };
                }
                if (stateNow.state === "decline") return { declined: true };
                if (stateNow.state === "unknown") {
                    const unknown = "The video choice expired on the phone. Add the file again.";
                    toast(unknown, "error");
                    return { error: unknown };
                }
            }
            const timeout = "The video prompt timed out on the phone. Add the file again.";
            toast(timeout, "error");
            return { error: timeout };
        } catch (error) {
            if (!active() || row.cancelled || (error && error.name === "AbortError")) return { cancelled: true };
            const message = "Could not reach the phone for the video choice: " +
                ((error && error.message) || "network error");
            toast(message, "error");
            return { error: message };
        }
    }

    function performUploadAttempt(file, row, promptId, identity, offset) {
        return new Promise((resolve) => {
            const xhr = new XMLHttpRequest();
            let settled = false;
            const settle = (result) => {
                if (settled) return;
                settled = true;
                resolve(result);
            };
            row.onCancel(() => {
                try { xhr.abort(); } catch (error) { /* already finished */ }
                row.finish("Cancelled", false);
                settle({ ok: false, cancelled: true });
            });
            if (row.cancelled) { settle({ ok: false, cancelled: true }); return; }
            const size = Number(file.size) || 0;
            if (size <= 0) {
                settle({ ok: false, error: "Empty files are not supported.", offset: 0, fatal: true });
                return;
            }
            // Saved downloads append at the last acknowledged server offset;
            // offset==size is a save-only retry with an empty body. Preview never uses
            // this whole-file upload path.
            const start = Math.max(0, Math.min(size, Number(offset) || 0));
            let url = "/api/upload?" +
                clientQuery() + "&name=" + encodeURIComponent(file.name);
            if (promptId) url += "&prompt=" + encodeURIComponent(promptId);
            if (start > 0) url += "&offset=" + start;
            xhr.open("POST", url);
            xhr.setRequestHeader("X-Kineto-Client-Id", clientId);
            xhr.setRequestHeader("X-Kineto-Client-Name", clientName);
            xhr.setRequestHeader("X-Kineto-Expected-Size", String(size));
            xhr.setRequestHeader("X-Kineto-Last-Modified", String(identity.lastModified || 0));
            xhr.setRequestHeader("X-Kineto-Fingerprint", String(identity.fingerprint || ""));
            xhr.setRequestHeader("X-Kineto-Upload-Key", identity.key);
            xhr.setRequestHeader("X-Kineto-Offset", String(start));
            if (start > 0 && start < size) {
                xhr.setRequestHeader("Content-Range", "bytes " + start + "-" + (size - 1) + "/" + size);
            }
            xhr.upload.addEventListener("progress", (event) => {
                if (!event.lengthComputable) return;
                const absolute = Math.min(size, start + Number(event.loaded || 0));
                row.lastOffset = absolute;
                row.progress(size > 0 ? absolute / size : 0, absolute, size || event.total);
            });
            xhr.addEventListener("load", () => {
                if (settled) return;
                let data = null;
                try { data = JSON.parse(xhr.responseText); } catch (error) { data = null; }
                if (xhr.status === 409) {
                    const rawOffset = xhr.getResponseHeader("X-Kineto-Offset");
                    if (rawOffset != null && rawOffset !== "") {
                        const serverOffset = Number(rawOffset);
                        if (Number.isFinite(serverOffset)) {
                            settle({
                                ok: false,
                                conflictOffset: Math.max(0, serverOffset),
                                error: (data && data.error) || "Resume offset changed."
                            });
                            return;
                        }
                    }
                    // A prompt/auth/active conflict without an offset must not be retried
                    // as offset 0, which would loop forever against the same rejection.
                    settle({
                        ok: false,
                        error: (data && data.error) || "The upload conflicted on the phone.",
                        fatal: true
                    });
                    return;
                }
                if (xhr.status >= 200 && xhr.status < 300) {
                    const skipped = !!(data && data.skipped === true);
                    row.lastOffset = size;
                    row.progress(1, size, size);
                    row.finish(
                        skipped ? "Skipped on the phone" : "Saved on the phone",
                        true
                    );
                    settle({ ok: true, skipped: skipped });
                    return;
                }
                if (xhr.status === 401) {
                    settle({ ok: false, cancelled: true, sessionExpired: true });
                    requirePin("Your session ended. Enter the PIN from the app.");
                    return;
                }
                const rawOffset = xhr.getResponseHeader("X-Kineto-Offset");
                let message = "Failed (HTTP " + xhr.status + ")";
                if (data && data.error) message = String(data.error);
                if (data && data.offset != null && Number.isFinite(Number(data.offset))) {
                    row.lastOffset = Math.max(0, Number(data.offset));
                } else if (rawOffset != null && rawOffset !== "") {
                    const serverOffset = Number(rawOffset);
                    if (Number.isFinite(serverOffset)) row.lastOffset = Math.max(0, serverOffset);
                }
                settle({
                    ok: false,
                    error: message,
                    offset: row.lastOffset,
                    saveRetry: !!(data && data.saveRetry === true),
                    fatal: xhr.status === 400 || xhr.status === 413 || xhr.status === 415
                });
            });
            xhr.addEventListener("error", () => {
                settle({ ok: false, error: "Network error", offset: row.lastOffset || start });
            });
            xhr.addEventListener("abort", () => {
                settle({ ok: false, cancelled: true });
            });
            try {
                const body = start <= 0
                    ? file
                    : (start < size ? file.slice(start) : new Blob([]));
                xhr.send(body);
            } catch (error) {
                settle({ ok: false, error: error.message || "Could not start upload" });
            }
        });
    }

    function uploadFailureText(result, streamMode) {
        if (result.saveRetry) {
            return result.error || "Received on the phone but not saved yet. Press Retry to save again.";
        }
        const clean = String(result.error || (streamMode ? "Preview failed" : "Upload failed"))
            .replace(/[.!?\s]+$/, "");
        return clean + (streamMode
            ? ". Press Retry to try the preview again."
            : ". Press Retry to resume.");
    }

    async function resumeUpload(file, row, promptId, streamMode, identity, initialOffset) {
        const size = Number(file.size) || 0;
        const uploadKey = identity.key;
        if (streamMode) {
            // Preview never uploads the file body. Start a metadata-only stream session;
            // the phone then pulls chunks from this tab over SSE on demand.
            row.setStatus("Starting preview...");
            const result = await startStreamSession(file, promptId);
            if (row.cancelled || result.cancelled) {
                row.finish("Cancelled", false);
                return false;
            }
            if (result.ok) {
                state.uploadOffsets.delete(uploadKey);
                const session = state.streamSessions.get(result.sessionId);
                if (session) session.row = row;
                row.finish("Previewing on the phone", true);
                row.streamActive(result.sessionId);
                fetchFiles(true);
                if (state.historyOpen) fetchHistory();
                return "saved";
            }
            const canRetry = !result.fatal && result.error !== "Empty files are not supported.";
            row.finish(uploadFailureText(result, true), false, canRetry);
            return false;
        }
        const stored = Number(state.uploadOffsets.get(uploadKey)) || 0;
        const saved = streamMode ? 0 : Math.max(0, Math.min(size,
            initialOffset != null ? (Number(initialOffset) || 0) : stored));
        let offset = saved;
        let conflictRetries = 0;
        while (true) {
            if (row.cancelled) { row.finish("Cancelled", false); return false; }
            const result = await performUploadAttempt(file, row, promptId, identity, offset);
            if (row.cancelled || result.cancelled) {
                row.finish("Cancelled", false);
                return false;
            }
            if (result.ok) {
                state.uploadOffsets.delete(uploadKey);
                fetchFiles(true);
                if (state.historyOpen) fetchHistory();
                return result.skipped ? "skipped" : "saved";
            }
            // One bounded re-sync after a 409 offset conflict. A conflict without an
            // X-Kineto-Offset header is fatal and never retried at offset 0.
            if (result.conflictOffset != null && conflictRetries < 1) {
                conflictRetries++;
                offset = Math.max(0, Math.min(size, Number(result.conflictOffset) || 0));
                if (!streamMode) state.uploadOffsets.set(uploadKey, offset);
                row.setStatus(offset >= size ? "Saving on the phone..." : "Resuming...");
                continue;
            }
            // A save retry at offset==size is one explicit attempt with an empty body.
            // It is reported separately and never auto-looped, so an unsaved file cannot
            // spin forever sending zero-byte requests.
            const keepRaw = result.offset != null && Number.isFinite(Number(result.offset))
                ? Number(result.offset)
                : (row.lastOffset || offset);
            const keep = Math.max(0, Math.min(size, keepRaw));
            if (!streamMode && size > 0) state.uploadOffsets.set(uploadKey, keep);
            // Never offer another empty-body save retry when the server still reports a
            // full .part after a save failure. The fixed server returns offset 0 and
            // reset saveRetry; this guard breaks loops against an older server too.
            const fullPartSaveFailure = !streamMode && size > 0 && keep >= size && result.saveRetry;
            const canRetry = !result.fatal && !fullPartSaveFailure &&
                result.error !== "Empty files are not supported.";
            row.finish(
                fullPartSaveFailure
                    ? "Could not save the file on the phone. Choose the file again to upload it."
                    : uploadFailureText(result, streamMode),
                false,
                canRetry
            );
            return false;
        }
    }

    async function uploadOne(file, row, runEpoch, sessionEpoch) {
        const active = () => runEpoch === state.uploadEpoch && sessionEpoch === state.sessionEpoch &&
            hasAccess() && !row.cancelled;
        if (!active()) { row.finish("Cancelled", false); return false; }
        const size = Number(file.size) || 0;
        if (size <= 0) {
            row.finish("Empty files are not supported.", false, false);
            return false;
        }
        const identity = await uploadIdentityFor(file);
        if (!active()) { row.finish("Cancelled", false); return false; }
        row.uploadKey = identity.key;
        state.uploadTasks.set(identity.key, {
            row: row, file: file, uploadKey: identity.key, epoch: sessionEpoch
        });
        let choice = { id: null, mode: "download" };
        if (isVideoFile(file)) {
            choice = await askVideoDecision(file, row, active);
            if (!active()) { row.finish("Cancelled", false); return false; }
            if (choice.cancelled) {
                row.finish("Cancelled", false);
                state.uploadTasks.delete(identity.key);
                return false;
            }
            if (choice.declined) {
                row.finish("Declined on the phone", false, false);
                state.uploadTasks.delete(identity.key);
                return false;
            }
            if (choice.error) {
                row.finish(choice.error, false, false);
                state.uploadTasks.delete(identity.key);
                return false;
            }
        }
        const promptId = choice && choice.id ? choice.id : null;
        const streamMode = !!(choice && choice.mode === "stream");
        if (streamMode) {
            row.setPreview(async () => {
                if (row.cancelled || sessionEpoch !== state.sessionEpoch || !hasAccess()) return false;
                row.setStreamStatus("Starting preview...");
                row.setPreviewBusy(true);
                const result = await startStreamSession(file, null);
                if (row.cancelled || sessionEpoch !== state.sessionEpoch || !hasAccess()) {
                    if (result && result.ok) handleStreamClosed(result.sessionId);
                    row.setPreviewBusy(false);
                    return false;
                }
                if (result.ok) {
                    const session = state.streamSessions.get(result.sessionId);
                    if (session) session.row = row;
                    row.streamActive(result.sessionId);
                    return true;
                }
                if (result.cancelled) {
                    row.setPreviewBusy(false);
                    return false;
                }
                row.streamFailed(null, result.error || "Preview failed");
                toast(result.error || "Preview failed", "error");
                return false;
            });
        }
        row.setRetry(() => {
            if (row.cancelled || sessionEpoch !== state.sessionEpoch || !hasAccess()) return;
            resumeUpload(file, row, promptId, streamMode, identity).then((outcome) => {
                if (outcome || row.cancelled) state.uploadTasks.delete(identity.key);
            });
        });
        const outcome = await resumeUpload(file, row, promptId, streamMode, identity);
        if (outcome || row.cancelled) state.uploadTasks.delete(identity.key);
        return outcome;
    }

    async function runUploads() {
        if (state.uploading || !hasAccess()) return;
        const sessionEpoch = state.sessionEpoch;
        const runEpoch = ++state.uploadEpoch;
        state.uploading = true;
        let saved = 0, skipped = 0, failed = 0;
        try {
            while (uploadQueue.length && runEpoch === state.uploadEpoch &&
                sessionEpoch === state.sessionEpoch && hasAccess()) {
                const file = uploadQueue.shift();
                const row = addUploadRow(file);
                const outcome = await uploadOne(file, row, runEpoch, sessionEpoch);
                if (outcome === "saved") saved++;
                else if (outcome === "skipped") skipped++;
                else if (!row.cancelled) failed++;
            }
        } finally {
            if (runEpoch === state.uploadEpoch && sessionEpoch === state.sessionEpoch) {
                state.uploading = false;
                if (hasAccess()) {
                    if (saved) toast(saved + (saved === 1 ? " file sent to the phone" : " files sent to the phone"), "ok");
                    if (skipped) toast(skipped + (skipped === 1 ? " file skipped on the phone" : " files skipped on the phone"), "");
                    if (failed) toast(failed + (failed === 1 ? " upload failed" : " uploads failed"), "error");
                    fetchFiles(true);
                    if (state.historyOpen) fetchHistory();
                }
            }
        }
    }

    function enqueueUploads(fileListLike) {
        if (!hasAccess()) return;
        const files = Array.from(fileListLike || []);
        if (!files.length) return;
        files.forEach((file) => uploadQueue.push(file));
        runUploads();
    }

    /* ---------------- paste anywhere and drag-drop ---------------- */

    function isEditableTarget(target) {
        if (!(target instanceof Element)) return false;
        if (target.isContentEditable) return true;
        const tag = target.tagName;
        return tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT";
    }

    function pastedStamp() {
        const now = new Date();
        const pad = (value) => String(value).padStart(2, "0");
        return now.getFullYear() + "-" + pad(now.getMonth() + 1) + "-" + pad(now.getDate()) +
            "-" + pad(now.getHours()) + pad(now.getMinutes()) + pad(now.getSeconds());
    }

    const MIME_EXTENSIONS = {
        "image/png": "png", "image/jpeg": "jpg", "image/jpg": "jpg", "image/gif": "gif",
        "image/webp": "webp", "image/bmp": "bmp", "image/svg+xml": "svg", "image/heic": "heic",
        "video/mp4": "mp4", "audio/mpeg": "mp3", "application/pdf": "pdf",
        "text/plain": "txt", "text/html": "html", "application/json": "json", "application/zip": "zip"
    };

    function extensionForFile(file) {
        const name = String((file && file.name) || "");
        const dot = name.lastIndexOf(".");
        if (dot > 0 && dot < name.length - 1) {
            const ext = name.slice(dot + 1).toLowerCase();
            if (/^[a-z0-9]{1,8}$/.test(ext)) return ext;
        }
        return MIME_EXTENSIONS[String((file && file.type) || "").toLowerCase()] || "bin";
    }

    function pastedFilesFrom(clipboardData) {
        const result = [];
        if (!clipboardData) return result;
        if (clipboardData.files && clipboardData.files.length) {
            Array.from(clipboardData.files).forEach((file) => result.push(file));
            return result;
        }
        if (clipboardData.items) {
            Array.from(clipboardData.items).forEach((item) => {
                if (item.kind === "file") {
                    const file = item.getAsFile();
                    if (file) result.push(file);
                }
            });
        }
        return result;
    }

    function handlePaste(event) {
        if (!hasAccess() || appView.hidden) return;
        const data = event.clipboardData;
        if (!data) return;
        const editable = isEditableTarget(event.target);
        const files = pastedFilesFrom(data);
        if (editable && (event.target === scratchpadInput || event.target === drawerScratchpadInput || !files.length)) return;
        const stamp = pastedStamp();
        if (files.length) {
            event.preventDefault();
            const uploads = files.map((file, index) => {
                const ext = extensionForFile(file);
                const isImage = String(file.type || "").startsWith("image/");
                const base = (isImage ? "Pasted image " : "Pasted file ") + stamp + (index ? " " + (index + 1) : "");
                const type = file.type || "application/octet-stream";
                try {
                    return new File([file], base + "." + ext, { type: type });
                } catch (error) {
                    const blob = file.slice(0, file.size, type);
                    try { blob.name = base + "." + ext; } catch (ignored) { /* keep native name */ }
                    return blob;
                }
            });
            enqueueUploads(uploads);
            toast(files.length === 1 ? "Pasted file queued for your phone." : files.length + " pasted files queued for your phone.", "ok");
            return;
        }
        const text = data.getData("text/plain");
        if (text && text.length) {
            event.preventDefault();
            const trimmed = text.trim();
            let base = "Pasted note " + stamp;
            if (trimmed && !/\s/.test(trimmed) && trimmed.length <= 36) {
                base = "Pasted " + trimmed.replace(/[^a-zA-Z0-9._-]/g, "_");
            } else if (trimmed) {
                const first = trimmed.split(/\r?\n/)[0].slice(0, 32).replace(/[^a-zA-Z0-9._ -]/g, "_").trim();
                if (first) base = "Pasted " + first;
            }
            const file = new File([text], base + ".txt", { type: "text/plain" });
            enqueueUploads([file]);
            toast("Pasted text queued as a file for your phone.", "ok");
        }
    }

    let dragDepth = 0;

    function dragHasFiles(event) {
        const data = event.dataTransfer;
        if (!data) return false;
        if (data.types) {
            for (let i = 0; i < data.types.length; i++) {
                if (data.types[i] === "Files") return true;
            }
        }
        return false;
    }

    function showDropOverlay(show) {
        dropOverlay.hidden = !show;
        dropOverlay.classList.toggle("over", !!show);
        dropZone.classList.toggle("over", !!show);
    }

    function resetDrag() {
        dragDepth = 0;
        showDropOverlay(false);
    }

    function flattenRelativePath(path) {
        return String(path || "")
            .replace(/\\/g, "/")
            .replace(/^\/+/, "")
            .replace(/\//g, "__");
    }

    function wrapRelativeFile(file, relativePath) {
        const name = flattenRelativePath(relativePath || (file && file.name) || "") || (file && file.name) || "file";
        try {
            return new File([file], name, {
                type: (file && file.type) || "application/octet-stream",
                lastModified: (file && file.lastModified) || Date.now()
            });
        } catch (error) {
            return file;
        }
    }

    function readAllDirectoryEntries(reader) {
        return new Promise((resolve) => {
            const all = [];
            function next() {
                reader.readEntries((batch) => {
                    if (!batch || !batch.length) { resolve(all); return; }
                    Array.from(batch).forEach((entry) => all.push(entry));
                    next();
                }, () => resolve(all));
            }
            next();
        });
    }

    async function walkDroppedEntry(entry, prefix, out) {
        if (!entry) return;
        if (entry.isFile) {
            const file = await new Promise((resolve) => {
                entry.file(resolve, () => resolve(null));
            });
            if (file) out.push(wrapRelativeFile(file, (prefix ? prefix + "__" : "") + file.name));
            return;
        }
        if (entry.isDirectory) {
            const children = await readAllDirectoryEntries(entry.createReader());
            const nextPrefix = prefix ? prefix + "__" + entry.name : entry.name;
            for (const child of children) await walkDroppedEntry(child, nextPrefix, out);
        }
    }

    async function collectDroppedFiles(dataTransfer) {
        const fallback = dataTransfer && dataTransfer.files ? Array.from(dataTransfer.files) : [];
        const items = dataTransfer && dataTransfer.items ? Array.from(dataTransfer.items) : [];
        const roots = items
            .map((item) => (item && item.webkitGetAsEntry ? item.webkitGetAsEntry() : null))
            .filter(Boolean);
        if (!roots.length) return fallback;
        const out = [];
        for (const root of roots) await walkDroppedEntry(root, "", out);
        return out.length ? out : fallback;
    }

    function filesFromFolderInput(fileList) {
        return Array.from(fileList || []).map((file) =>
            wrapRelativeFile(file, file.webkitRelativePath || file.name)
        );
    }
    /* ---------------- tabs, drawer, settings, palette ---------------- */

    function switchTab(tab) {
        const order = ["files", "notes", "queue"];
        state.tab = order.indexOf(tab) >= 0 ? tab : "files";
        const index = order.indexOf(state.tab);
        tabBtns.forEach((btn) => btn.setAttribute("aria-selected", btn.dataset.tab === state.tab ? "true" : "false"));
        tabThumb.style.transform = "translateX(calc(" + index + " * (100% + 4px)))";
        tabFiles.hidden = state.tab !== "files";
        tabNotes.hidden = state.tab !== "notes";
        tabQueue.hidden = state.tab !== "queue";
        if (state.tab === "queue") { state.queueSig = ""; renderQueue(); }
        updateBulk();
    }

    function setFilter(filter) {
        const allowed = ["all", "videos", "images", "docs", "audio"];
        state.filter = allowed.indexOf(filter) >= 0 ? filter : "all";
        filterPills.forEach((pill) => pill.setAttribute("aria-pressed", pill.dataset.filter === state.filter ? "true" : "false"));
        renderFiles();
    }

    function openDrawer() {
        if (!hasAccess()) return;
        state.drawerOpen = true;
        drawerClipboardInput.value = clipboardInput.value;
        drawerScratchpadInput.value = scratchpadInput.value;
        drawerScrim.hidden = false;
        quickDrawer.hidden = false;
        updateScratchpadStatus();
    }

    function closeDrawer() {
        state.drawerOpen = false;
        drawerScrim.hidden = true;
        quickDrawer.hidden = true;
    }

    function toggleDrawer() {
        if (state.drawerOpen) closeDrawer(); else openDrawer();
    }

    function openSettings() {
        state.settingsOpen = true;
        settingsConnection.textContent = location.origin + " · " + transportLabel() + " · " +
            (location.protocol === "https:" ? "HTTPS (8443)" : "HTTP (8080)");
        setupTrustGuide();
        refreshCertInfo();
        updateAutoSaveUi();
        setReduceMotion.checked = state.reduceMotion;
        if (typeof applyTheme === "function") applyTheme();
        settingsModal.hidden = false;
    }

    function closeSettings() {
        state.settingsOpen = false;
        settingsModal.hidden = true;
    }

    function savedReducePref() {
        try { return localStorage.getItem(REDUCE_MOTION_KEY); } catch (error) { return null; }
    }

    function savedThemePref() {
        try {
            const value = localStorage.getItem(THEME_KEY);
            return value === "light" || value === "dark" ? value : "system";
        } catch (error) { return "system"; }
    }

    const mqTheme = window.matchMedia ? window.matchMedia("(prefers-color-scheme: light)") : null;

    /** Applies System / Light / Dark: no data-theme follows the system, light or dark pins it. */
    function applyTheme() {
        const pref = savedThemePref();
        const root = document.documentElement;
        if (pref === "system") delete root.dataset.theme; else root.dataset.theme = pref;
        const dark = pref === "dark" || (pref === "system" && !(mqTheme && mqTheme.matches));
        const meta = document.querySelector('meta[name="theme-color"]');
        if (meta) meta.setAttribute("content", dark ? "#000000" : "#FFFFFF");
        themeChoiceBtns.forEach((btn) => {
            const on = btn.dataset.themeChoice === pref;
            btn.setAttribute("aria-checked", String(on));
            btn.tabIndex = on ? 0 : -1;
        });
    }

    const mqReduce = window.matchMedia ? window.matchMedia("(prefers-reduced-motion: reduce)") : null;

    function applyReduceMotion() {
        const saved = savedReducePref();
        const on = saved === "1" || (saved === null && !!(mqReduce && mqReduce.matches));
        state.reduceMotion = on;
        document.documentElement.classList.toggle("reduce-motion", on);
        if (setReduceMotion) setReduceMotion.checked = on;
    }

    function clearLocalData() {
        try {
            localStorage.removeItem(PLAYBACK_KEY);
            localStorage.removeItem(CLIP_RECENT_KEY);
            localStorage.removeItem(HISTORY_DOWNLOADED_KEY);
            localStorage.removeItem(SAVED_NAMES_KEY);
        } catch (error) { /* private mode */ }
        state.playback = {};
        state.clipboardRecent = [];
        state.historyDownloaded = new Set();
        state.savedNames = new Set();
        renderRecentClipboard();
        if (state.historyOpen) renderHistory();
        toast("Local page data cleared.", "ok");
    }

    function refreshAll() {
        refreshAuthInfo();
        fetchFiles(true);
        fetchClipboard(true);
        fetchScratchpad(true);
        if (state.historyOpen) fetchHistory();
    }

    function paletteCommands() {
        return [
            { label: "Switch to Files", hint: "Tab", run: () => switchTab("files") },
            { label: "Switch to Notes & Clipboard", hint: "Tab", run: () => switchTab("notes") },
            { label: "Switch to Queue", hint: "Tab", run: () => switchTab("queue") },
            { label: "Toggle Quick Notes & Clipboard", hint: "Alt+S", run: () => toggleDrawer() },
            { label: "Refresh files and notes", hint: "Sync", run: () => refreshAll() },
            { label: "Play selected file", hint: "Space", run: () => openActivePlayer() },
            { label: "Download selected file", hint: "Enter", run: () => saveActiveFile() },
            { label: "Download all files", hint: "", run: () => { if (state.files.length) downloadFiles(state.files.slice()); } },
            { label: "Toggle auto-save incoming files", hint: state.autoSave ? "On" : "Off", run: () => setAutoSaveEnabled(!state.autoSave) },
            { label: "Clear finished transfers", hint: "Queue", run: () => { switchTab("queue"); clearFinished(); } },
            { label: "Open transfer history", hint: "", run: () => openHistory() },
            { label: "Open Settings", hint: "", run: () => openSettings() },
            { label: "Focus clipboard", hint: "Notes", run: () => { switchTab("notes"); clipboardInput.focus(); } },
            { label: "Focus scratchpad", hint: "Notes", run: () => { switchTab("notes"); scratchpadInput.focus(); } },
            { label: "Lock this tab", hint: "", run: () => lockApp() }
        ];
    }

    function openPalette() {
        if (!hasAccess() || appView.hidden) return;
        state.paletteOpen = true;
        paletteInput.value = "";
        paletteModal.hidden = false;
        renderPalette("");
        setTimeout(() => paletteInput.focus(), 0);
    }

    function closePalette() {
        state.paletteOpen = false;
        if (paletteModal) paletteModal.hidden = true;
    }

    function renderPalette(query) {
        const text = String(query || "").trim().toLowerCase();
        const all = paletteCommands();
        state.paletteItems = all.filter((item) => !text || item.label.toLowerCase().indexOf(text) >= 0);
        if (state.paletteIndex >= state.paletteItems.length) state.paletteIndex = 0;
        paletteList.textContent = "";
        if (!state.paletteItems.length) {
            const empty = document.createElement("li");
            empty.className = "palette-empty";
            empty.textContent = "No command matches.";
            paletteList.appendChild(empty);
            return;
        }
        state.paletteItems.forEach((item, index) => {
            const li = document.createElement("li");
            li.className = "palette-item";
            li.setAttribute("role", "option");
            li.setAttribute("aria-selected", index === state.paletteIndex ? "true" : "false");
            const label = document.createElement("span");
            label.textContent = item.label;
            const hint = document.createElement("small");
            hint.textContent = item.hint || "";
            li.append(label, hint);
            li.addEventListener("mousedown", (event) => {
                event.preventDefault();
                runPaletteItem(index);
            });
            paletteList.appendChild(li);
        });
    }

    function updatePaletteSelection() {
        Array.from(paletteList.children).forEach((li, index) => {
            li.setAttribute("aria-selected", index === state.paletteIndex ? "true" : "false");
            if (index === state.paletteIndex && li.scrollIntoView) li.scrollIntoView({ block: "nearest" });
        });
    }

    function runPaletteItem(index) {
        const item = state.paletteItems[index];
        if (!item) return;
        closePalette();
        item.run();
    }

    /* ---------------- event wiring ---------------- */

    pinForm.addEventListener("submit", (event) => {
        event.preventDefault();
        connect(pinInput.value);
    });

    [modeTrustedBtn, modePinBtn, pinGuestBtn].forEach((btn) => {
        btn.addEventListener("click", () => { selectMode(btn.dataset.mode); pinInput.focus(); });
    });

    sessionClipboard.addEventListener("change", () => { state.clipboardTouched = true; });

    duplicateSkipBtn.addEventListener("click", () => finishDuplicatePrompt("skip"));
    duplicateAutoBtn.addEventListener("click", () => finishDuplicatePrompt("auto"));
    duplicateOverwriteBtn.addEventListener("click", () => finishDuplicatePrompt("overwrite"));
    duplicateModal.addEventListener("click", (event) => {
        if (event.target === duplicateModal) finishDuplicatePrompt("auto");
    });

    pinRevealBtn.addEventListener("click", () => {
        setPinReveal(pinInput.type === "password");
        pinInput.focus();
    });
    pinInput.addEventListener("input", () => {
        pinInput.value = pinInput.value.replace(/\D/g, "").slice(0, 4);
    });

    tabBtns.forEach((btn) => btn.addEventListener("click", () => switchTab(btn.dataset.tab)));
    paletteBtn.addEventListener("click", openPalette);
    refreshBtn.addEventListener("click", refreshAll);
    settingsBtn.addEventListener("click", openSettings);
    lockBtn.addEventListener("click", () => lockApp("Locked. Enter the PIN from the app to reconnect."));

    filterPills.forEach((pill) => pill.addEventListener("click", () => setFilter(pill.dataset.filter)));

    chooseBtn.addEventListener("click", (event) => { event.stopPropagation(); fileInput.click(); });
    if (folderBtn) folderBtn.addEventListener("click", (event) => { event.stopPropagation(); folderInput.click(); });
    if (folderInput) folderInput.addEventListener("change", () => {
        const files = filesFromFolderInput(folderInput.files);
        folderInput.value = "";
        if (!files.length) return;
        enqueueUploads(files);
        toast(files.length === 1 ? "Folder file queued for your phone." : files.length + " folder files queued for your phone.", "ok");
    });
    dropZone.addEventListener("click", (event) => {
        if (event.target instanceof Element && event.target.closest("button")) return;
        fileInput.click();
    });
    dropZone.addEventListener("keydown", (event) => {
        if (event.key === "Enter" || event.key === " ") {
            event.preventDefault();
            fileInput.click();
        }
    });
    fileInput.addEventListener("change", () => {
        enqueueUploads(fileInput.files);
        fileInput.value = "";
    });
    downloadAllBtn.addEventListener("click", () => downloadFiles(state.files.slice()));

    bulkDownloadBtn.addEventListener("click", () => {
        downloadFiles(state.files.filter((file) => state.selected.has(file.id)));
    });
    bulkRemoveBtn.addEventListener("click", removeSelected);
    bulkClearBtn.addEventListener("click", () => { state.selected.clear(); rowCache.forEach((entry) => { entry.check.checked = false; }); updateBulk(); });

    historyOpenBtn.addEventListener("click", openHistory);
    historyCloseBtn.addEventListener("click", closeHistory);
    historyRefreshBtn.addEventListener("click", fetchHistory);
    historyTabs.forEach((tab) => tab.addEventListener("click", () => setHistoryFilter(tab.dataset.hfilter)));
    historyModal.addEventListener("click", (event) => { if (event.target === historyModal) closeHistory(); });

    clearFinishedBtn.addEventListener("click", clearFinished);
    clearFinishedInlineBtn.addEventListener("click", clearFinished);
    clearQueueBtn.addEventListener("click", clearQueue);
    autoSaveToggle.addEventListener("change", () => setAutoSaveEnabled(autoSaveToggle.checked));
    setAutoSave.addEventListener("change", () => setAutoSaveEnabled(setAutoSave.checked));

    clipboardCopyBtn.addEventListener("click", copyClipboard);
    clipboardSendBtn.addEventListener("click", sendClipboard);
    clipboardClearBtn.addEventListener("click", clearClipboard);
    clipboardOpenLinkBtn.addEventListener("click", openClipboardLink);
    clipboardSaveLinkBtn.addEventListener("click", saveClipboardLink);
    clipboardInput.addEventListener("input", () => {
        state.clipboardDirty = true;
        if (document.activeElement !== drawerClipboardInput) drawerClipboardInput.value = clipboardInput.value;
        updateClipboardStatus();
    });
    clipboardInput.addEventListener("keydown", (event) => {
        if (event.key === "Enter" && (event.ctrlKey || event.metaKey)) {
            event.preventDefault();
            sendClipboard();
        }
    });

    drawerClipboardInput.addEventListener("input", () => {
        clipboardInput.value = drawerClipboardInput.value;
        state.clipboardDirty = true;
        updateClipboardStatus();
    });
    drawerClipboardCopyBtn.addEventListener("click", copyClipboard);
    drawerClipboardSendBtn.addEventListener("click", sendClipboard);

    scratchpadInput.addEventListener("input", () => {
        if (document.activeElement !== drawerScratchpadInput) drawerScratchpadInput.value = scratchpadInput.value;
        onScratchpadInput();
    });
    drawerScratchpadInput.addEventListener("input", () => {
        scratchpadInput.value = drawerScratchpadInput.value;
        onScratchpadInput();
    });
    scratchpadCopyBtn.addEventListener("click", copyScratchpad);
    scratchpadClearBtn.addEventListener("click", clearScratchpad);

    drawerCloseBtn.addEventListener("click", closeDrawer);
    drawerScrim.addEventListener("click", closeDrawer);

    settingsCloseBtn.addEventListener("click", closeSettings);
    settingsModal.addEventListener("click", (event) => { if (event.target === settingsModal) closeSettings(); });
    settingsLockBtn.addEventListener("click", () => { closeSettings(); lockApp("Locked. Enter the PIN from the app to reconnect."); });
    clearLocalBtn.addEventListener("click", clearLocalData);
    setReduceMotion.addEventListener("change", () => {
        try { localStorage.setItem(REDUCE_MOTION_KEY, setReduceMotion.checked ? "1" : "0"); } catch (error) { /* private mode */ }
        applyReduceMotion();
    });
    themeChoiceBtns.forEach((btn) => {
        btn.addEventListener("click", () => {
            const choice = btn.dataset.themeChoice;
            try {
                if (choice === "system") localStorage.removeItem(THEME_KEY);
                else localStorage.setItem(THEME_KEY, choice);
            } catch (error) { /* private mode */ }
            applyTheme();
        });
    });
    trustGuideToggle.addEventListener("click", () => {
        const open = trustGuideBody.hidden;
        trustGuideBody.hidden = !open;
        trustGuideToggle.setAttribute("aria-expanded", String(open));
        if (open) setupTrustGuide();
    });
    copyCmdBtns.forEach((btn) => {
        btn.addEventListener("click", () => copyTextToPc(resolveCopyCommand(btn), "Command copied."));
    });

    paletteInput.addEventListener("input", () => {
        state.paletteIndex = 0;
        renderPalette(paletteInput.value);
    });
    paletteInput.addEventListener("keydown", (event) => {
        if (event.key === "ArrowDown" || event.key === "ArrowUp") {
            event.preventDefault();
            if (!state.paletteItems.length) return;
            const delta = event.key === "ArrowDown" ? 1 : -1;
            state.paletteIndex = (state.paletteIndex + delta + state.paletteItems.length) % state.paletteItems.length;
            updatePaletteSelection();
            return;
        }
        if (event.key === "Enter") {
            event.preventDefault();
            runPaletteItem(state.paletteIndex);
        }
    });
    paletteModal.addEventListener("click", (event) => { if (event.target === paletteModal) closePalette(); });

    playerMinBtn.addEventListener("click", minimizePlayer);
    pipRestoreBtn.addEventListener("click", restorePlayer);
    playerCloseBtn.addEventListener("click", () => closePlayer(true));
    pipCloseBtn.addEventListener("click", () => closePlayer(true));
    if (playerRetryBtn) playerRetryBtn.addEventListener("click", () => {
        if (!state.player || !state.playerFile) return;
        state.playerRetries = 0;
        clearPlayerRetryTimer();
        retryPlayerStream(false);
    });
    if (playerDownloadBtn) playerDownloadBtn.addEventListener("click", () => {
        const file = state.playerFile;
        if (!file) return;
        closePlayer(true);
        downloadFiles([file]);
    });
    playerBackdrop.addEventListener("click", minimizePlayer);
    resumePill.addEventListener("click", () => {
        const media = state.player;
        if (!media) return;
        try { media.currentTime = 0; } catch (error) { /* ignore */ }
        hideResumePill();
        delete state.playback[state.playerKey];
        savePlaybackMap();
        syncPlaybackToServer({
            id: state.playingId,
            key: state.playerKey,
            positionMs: 0,
            durationMs: Math.round((Number(media.duration) || 0) * 1000)
        }, false);
        media.play().catch(() => {});
    });

    document.addEventListener("paste", handlePaste);
    document.addEventListener("click", (event) => {
        if (event.target instanceof Element && event.target.closest(".more-wrap")) return;
        closeRowMenus();
    });

    window.addEventListener("dragenter", (event) => {
        if (!dragHasFiles(event)) return;
        event.preventDefault();
        if (!hasAccess() || appView.hidden) return;
        dragDepth++;
        showDropOverlay(true);
    });
    window.addEventListener("dragover", (event) => {
        if (!dragHasFiles(event)) return;
        event.preventDefault();
        if (!hasAccess() || appView.hidden) return;
        if (event.dataTransfer) event.dataTransfer.dropEffect = "copy";
        showDropOverlay(true);
    });
    window.addEventListener("dragleave", (event) => {
        if (!dragHasFiles(event)) return;
        if (!event.relatedTarget) { resetDrag(); return; }
        if (dragDepth > 0) dragDepth--;
        if (dragDepth <= 0) resetDrag();
    });
    window.addEventListener("drop", (event) => {
        if (!dragHasFiles(event)) return;
        event.preventDefault();
        resetDrag();
        if (!hasAccess() || appView.hidden) return;
        const transfer = event.dataTransfer;
        collectDroppedFiles(transfer).then((files) => {
            if (!files.length) return;
            enqueueUploads(files);
            toast(files.length === 1 ? "File queued for your phone." : files.length + " files queued for your phone.", "ok");
        }).catch(() => { /* ignore unreadable drops */ });
    });
    window.addEventListener("dragend", resetDrag);

    document.addEventListener("visibilitychange", () => {
        if (!document.hidden && hasAccess()) {
            fetchFiles(false);
            fetchClipboard(false);
            fetchScratchpad(false);
            refreshAuthInfo();
            if (state.historyOpen) fetchHistory();
        }
    });

    // Closing/reloading the PC tab retires its preview source immediately. The phone
    // shows "source device disconnected" with a Retry button instead of exiting.
    window.addEventListener("pagehide", () => closeAllStreamSources());
    window.addEventListener("beforeunload", () => closeAllStreamSources());

    /* squash-and-settle press for pointer input */
    const PRESS_SELECTOR = ".btn, .icon-btn, .micro-btn, .filter-pill, .tab-btn, .mode-opt, .guide-toggle, .press";
    function clearPressed() {
        document.querySelectorAll(".is-pressed").forEach((node) => node.classList.remove("is-pressed"));
    }
    document.addEventListener("pointerdown", (event) => {
        if (!(event.target instanceof Element)) return;
        const target = event.target.closest(PRESS_SELECTOR);
        if (!target || target.disabled) return;
        target.classList.add("is-pressed");
    });
    window.addEventListener("pointerup", clearPressed);
    window.addEventListener("pointercancel", clearPressed);
    window.addEventListener("blur", clearPressed);

    document.addEventListener("keydown", (event) => {
        const mod = event.ctrlKey || event.metaKey;
        if (mod && !event.altKey && event.key.toLowerCase() === "k") {
            event.preventDefault();
            if (!hasAccess() || appView.hidden) return;
            if (state.paletteOpen) closePalette(); else openPalette();
            return;
        }
        if ((event.key === " " || event.key === "Enter") && !event.ctrlKey && !event.metaKey && !event.altKey) {
            const active = document.activeElement;
            if (active instanceof Element && active.matches(PRESS_SELECTOR) && !active.disabled && !isEditableTarget(active)) {
                active.classList.add("is-pressed");
            }
        }
        if (event.key === "Escape") {
            if (state.duplicatePrompt) { event.preventDefault(); finishDuplicatePrompt("auto"); return; }
            if (state.paletteOpen) { event.preventDefault(); closePalette(); return; }
            if (state.settingsOpen) { event.preventDefault(); closeSettings(); return; }
            if (state.historyOpen) { event.preventDefault(); closeHistory(); return; }
            if (state.drawerOpen) { event.preventDefault(); closeDrawer(); return; }
            const menuOpen = Array.from(rowCache.values()).some((entry) => {
                const menu = entry.row.querySelector(".row-menu");
                return menu && !menu.hidden;
            });
            if (menuOpen) { event.preventDefault(); closeRowMenus(); return; }
            if (!playerLayer.hidden) {
                event.preventDefault();
                if (state.pip) closePlayer(true); else minimizePlayer();
                return;
            }
            return;
        }
        if (event.altKey && !event.ctrlKey && !event.metaKey && !event.shiftKey &&
            (event.key === "s" || event.key === "S")) {
            if (!hasAccess() || appView.hidden) return;
            event.preventDefault();
            toggleDrawer();
            return;
        }
        if (!hasAccess() || appView.hidden) return;
        if (state.paletteOpen) return;
        const typing = isEditableTarget(event.target);
        const onControl = event.target instanceof Element &&
            !!event.target.closest("button, a, input, textarea, select, [contenteditable='true']");
        if (!playerLayer.hidden) {
            if ((event.key === " " || event.code === "Space") && !typing && !onControl) {
                event.preventDefault();
                togglePlay();
            }
            return;
        }
        if (typing || state.settingsOpen || state.historyOpen || state.drawerOpen) return;
        if (event.altKey || event.ctrlKey || event.metaKey) return;
        if (state.tab !== "files") return;
        if (event.key === "ArrowDown" || event.key === "ArrowUp") {
            event.preventDefault();
            moveActiveFile(event.key === "ArrowDown" ? 1 : -1);
            return;
        }
        if (event.key === " " || event.code === "Space") {
            if (onControl) return;
            event.preventDefault();
            openActivePlayer();
            return;
        }
        if (event.key === "Enter") {
            if (onControl) return;
            event.preventDefault();
            saveActiveFile();
            return;
        }
        if (event.key === "Delete") {
            event.preventDefault();
            dismissActiveFile();
        }
    });
    document.addEventListener("keyup", (event) => {
        if (event.key === " " || event.key === "Enter") clearPressed();
    });

    /* ---------------- boot ---------------- */

    (function boot() {
        state.autoSave = loadAutoSave();
        updateAutoSaveUi();
        state.historyDownloaded = loadDownloadedHistory();
        state.savedNames = loadSavedNames();
        state.playback = loadPlaybackMap();
        state.clipboardRecent = loadRecentClipboard();
        applyReduceMotion();
        applyTheme();
        if (mqTheme) {
            const onThemeChange = () => { if (savedThemePref() === "system") applyTheme(); };
            if (mqTheme.addEventListener) mqTheme.addEventListener("change", onThemeChange);
            else if (mqTheme.addListener) mqTheme.addListener(onThemeChange);
        }
        if (mqReduce) {
            const onChange = () => { if (savedReducePref() === null) applyReduceMotion(); };
            if (mqReduce.addEventListener) mqReduce.addEventListener("change", onChange);
            else if (mqReduce.addListener) mqReduce.addListener(onChange);
        }
        renderRecentClipboard();
        resetClipboard();
        resetScratchpad();
        const params = new URLSearchParams(location.search);
        const fromLink = (params.get("pin") || "").replace(/\D/g, "").slice(0, 4);
        state.bootPin = fromLink.length === 4 ? fromLink : "";
        selectMode("pin");
        refreshCertInfo();
        checkSession();
    })();
