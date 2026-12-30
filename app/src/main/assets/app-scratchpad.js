"use strict";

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


