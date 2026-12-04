/**
 * subapp-export-bridge.js — Cầu nối xuất tệp (Âm thanh, Video, Ảnh, PDF, ZIP, Phụ đề)
 * chạy ở MỌI khung (kể cả iframe lồng 2 tầng lazy-load như vouy-studio -> vo-uy-media-studio
 * và các tên miền con *.vouy.io.vn như ttsg.vouy.io.vn, d.vouy.io.vn).
 *
 * Bắt trọn:
 *  - FileSaver.js: window.saveAs(blob, fileName)
 *  - Thẻ <a download href="blob:..."> / <a download href="data:..."> (click(), dispatchEvent(), bấm trực tiếp)
 *
 * Chia nhỏ từng mảnh 512KB gửi thẳng vào ChunkedBlobExporter Native -> lưu đúng vào thư mục người dùng đã chọn
 * (Thư mục công khai Music/Movies/Pictures/Download, Download/VoUy, hoặc Thư mục tùy ý / Thẻ nhớ SD qua SAF).
 */
(function initVouySubappExportBridge() {
    if (window.__VOUY_SUBAPP_EXPORT_HOOKED__) return;
    const native = window.VouyNative;
    if (!native || typeof native.beginSaveFile !== 'function') return;

    window.__VOUY_SUBAPP_EXPORT_HOOKED__ = true;
    window.__VOUY_BLOB_HOOKED__ = true;

    const CHUNK_SIZE = 512 * 1024;
    const activeUrlExports = new Set();
    const blobRegistry = new Map();

    // Ghi nhớ Blob gốc từ URL.createObjectURL để tránh race-condition khi app con gọi URL.revokeObjectURL ngay sau a.click()
    try {
        if (window.URL && typeof window.URL.createObjectURL === 'function') {
            const origCreate = window.URL.createObjectURL.bind(window.URL);
            const origRevoke = typeof window.URL.revokeObjectURL === 'function'
                ? window.URL.revokeObjectURL.bind(window.URL)
                : null;

            window.URL.createObjectURL = function (obj) {
                const url = origCreate(obj);
                try {
                    if (url && typeof Blob !== 'undefined' && obj instanceof Blob) {
                        blobRegistry.set(url, obj);
                        // Giới hạn bộ nhớ tối đa 40 entry gần nhất
                        if (blobRegistry.size > 40) {
                            const oldest = blobRegistry.keys().next().value;
                            if (oldest) blobRegistry.delete(oldest);
                        }
                    }
                } catch (_e) {}
                return url;
            };

            if (origRevoke) {
                window.URL.revokeObjectURL = function (url) {
                    const keyUrl = String(url || '');
                    setTimeout(() => {
                        blobRegistry.delete(keyUrl);
                        try { origRevoke(url); } catch (_e) {}
                    }, 4000);
                };
            }
        }
    } catch (_e) {}

    function arrayBufferToBase64(buffer) {
        const bytes = new Uint8Array(buffer);
        const step = 0x8000;
        const parts = [];
        for (let i = 0; i < bytes.length; i += step) {
            parts.push(String.fromCharCode.apply(null, bytes.subarray(i, i + step)));
        }
        return btoa(parts.join(''));
    }

    async function streamBlobDirectToNative(blob, suggestedName, mimeHint) {
        if (!blob || typeof blob.slice !== 'function') return false;
        let sessionId = '';
        const mime = String(mimeHint || blob.type || 'application/octet-stream').split(';')[0].trim();
        const fileName = (suggestedName && String(suggestedName).trim())
            ? String(suggestedName).trim()
            : `vouy-export-${Date.now()}`;

        try {
            if (blob.size >= 1500000) {
                try { native.onFileExportStarted?.(fileName); } catch (_e) {}
            }
            sessionId = native.beginSaveFile(fileName, mime, Number(blob.size) || 0);
            if (!sessionId) {
                try { native.onFileExportError?.(fileName); } catch (_e) {}
                return false;
            }

            const total = blob.size;
            let offset = 0;
            while (offset < total) {
                const end = Math.min(offset + CHUNK_SIZE, total);
                const sliceBuf = await blob.slice(offset, end).arrayBuffer();
                const ok = native.appendFileChunk(sessionId, arrayBufferToBase64(sliceBuf));
                if (!ok) {
                    try { native.cancelSaveFile?.(sessionId); } catch (_e) {}
                    try { native.onFileExportError?.(fileName); } catch (_e) {}
                    return false;
                }
                offset = end;
            }
            const committed = native.commitSaveFile(sessionId);
            if (!committed) {
                try { native.onFileExportError?.(fileName); } catch (_e) {}
            }
            return Boolean(committed);
        } catch (err) {
            console.error('[VouySubappExport] Stream blob error:', err);
            if (sessionId) {
                try { native.cancelSaveFile?.(sessionId); } catch (_e) {}
            }
            try { native.onFileExportError?.(fileName); } catch (_e) {}
            return false;
        }
    }

    async function exportUrlToNative(url, suggestedName, mimeHint) {
        if (!url) return false;
        const key = `${url}|${suggestedName || ''}`;
        if (activeUrlExports.has(key)) return true;
        activeUrlExports.add(key);
        try {
            const directBlob = blobRegistry.get(url);
            if (directBlob) {
                return await streamBlobDirectToNative(directBlob, suggestedName, mimeHint || directBlob.type);
            }
            const response = await fetch(url);
            const blob = await response.blob();
            return await streamBlobDirectToNative(blob, suggestedName, mimeHint || blob.type);
        } catch (err) {
            console.error('[VouySubappExport] Fetch URL error:', err);
            try { native.onFileExportError?.(String(suggestedName || 'tệp')); } catch (_e) {}
            return false;
        } finally {
            setTimeout(() => activeUrlExports.delete(key), 1500);
        }
    }

    // Cho phép MainActivity gọi lại khi WebView DownloadListener bắt được blob:/data:
    window.__VOUY_EXPORT_BLOB__ = function (blobUrl, suggestedName, mimeType) {
        if (!blobUrl) return false;
        exportUrlToNative(String(blobUrl), suggestedName, mimeType);
        return true;
    };

    function interceptAnchor(anchor) {
        try {
            if (!anchor) return false;
            const href = anchor.getAttribute?.('href') || anchor.href || '';
            const hasDownload = anchor.hasAttribute?.('download') || Boolean(anchor.download);
            const dlName = anchor.getAttribute?.('download') || anchor.download || '';
            if (href.startsWith('blob:') && (hasDownload || !anchor.isConnected)) {
                exportUrlToNative(href, dlName, '');
                return true;
            }
            if (href.startsWith('data:') && hasDownload) {
                exportUrlToNative(href, dlName, '');
                return true;
            }
        } catch (_e) {}
        return false;
    }

    // 1. Bắt a.click() và a.dispatchEvent(click)
    try {
        const AnchorProto = window.HTMLAnchorElement && window.HTMLAnchorElement.prototype;
        if (AnchorProto) {
            const origClick = AnchorProto.click;
            AnchorProto.click = function (...args) {
                if (interceptAnchor(this)) return;
                return origClick.apply(this, args);
            };
            const origDispatch = AnchorProto.dispatchEvent;
            if (typeof origDispatch === 'function') {
                AnchorProto.dispatchEvent = function (ev) {
                    if (ev && ev.type === 'click' && interceptAnchor(this)) {
                        return true;
                    }
                    return origDispatch.call(this, ev);
                };
            }
        }
    } catch (_e) {}

    // 2. Bắt người dùng chạm trực tiếp các nút <a href="blob:..." download> / <a href="data:..." download>
    document.addEventListener('click', (ev) => {
        const a = ev.target && ev.target.closest ? ev.target.closest('a[href]') : null;
        if (!a) return;
        if (interceptAnchor(a)) {
            ev.preventDefault();
            ev.stopPropagation();
        }
    }, true);

    // 3. Bắt trực tiếp FileSaver.js window.saveAs(blob, name) (cả trước & sau khi thư viện tải xong)
    function wrapSaveAs(fn) {
        if (typeof fn !== 'function' || fn.__VOUY_WRAPPED__) return fn;
        const wrapped = function (blobOrUrl, name, opts) {
            try {
                if (typeof Blob !== 'undefined' && blobOrUrl instanceof Blob) {
                    streamBlobDirectToNative(blobOrUrl, name, blobOrUrl.type);
                    return;
                }
                if (typeof blobOrUrl === 'string' && (blobOrUrl.startsWith('blob:') || blobOrUrl.startsWith('data:'))) {
                    exportUrlToNative(blobOrUrl, name, '');
                    return;
                }
            } catch (_e) {}
            return fn.call(this, blobOrUrl, name, opts);
        };
        wrapped.__VOUY_WRAPPED__ = true;
        return wrapped;
    }

    try {
        let currentSaveAs = typeof window.saveAs === 'function' ? wrapSaveAs(window.saveAs) : undefined;
        Object.defineProperty(window, 'saveAs', {
            configurable: true,
            enumerable: true,
            get() { return currentSaveAs; },
            set(v) { currentSaveAs = wrapSaveAs(v); }
        });
    } catch (_e) {
        window.addEventListener('load', () => {
            if (typeof window.saveAs === 'function') {
                window.saveAs = wrapSaveAs(window.saveAs);
            }
        }, { once: true });
    }
})();
