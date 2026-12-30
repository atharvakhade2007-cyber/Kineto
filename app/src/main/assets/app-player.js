"use strict";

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


