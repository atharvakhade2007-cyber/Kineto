"use strict";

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


