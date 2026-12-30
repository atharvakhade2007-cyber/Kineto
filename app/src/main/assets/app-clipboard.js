"use strict";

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


