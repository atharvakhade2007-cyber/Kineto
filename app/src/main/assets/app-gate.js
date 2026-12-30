"use strict";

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


