"use strict";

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

