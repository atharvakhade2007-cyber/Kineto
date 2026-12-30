"use strict";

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
        const httpWarning = el("httpWarning");
        if (httpWarning) httpWarning.hidden = location.protocol !== "http:";
        selectMode("pin");
        refreshCertInfo();
        checkSession();
    })();

