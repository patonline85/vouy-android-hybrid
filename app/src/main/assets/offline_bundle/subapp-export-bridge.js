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

    // 0A. ĐỒNG BỘ CHIA SẺ HỆ THỐNG ANDROID CHO MỌI KHUNG (*.vouy.io.vn) KHI WEBVIEW KHÔNG CÓ navigator.share
    try {
        if (typeof native.shareContent === 'function' && typeof navigator.share !== 'function') {
            navigator.share = function (shareData) {
                return new Promise((resolve, reject) => {
                    try {
                        const d = shareData || {};
                        const title = String(d.title || document.title || 'Vô Úy Blog');
                        const text = String(d.text || '');
                        const url = String(d.url || window.location.href || '');
                        native.shareContent(title, text, url);
                        resolve();
                    } catch (err) {
                        reject(err);
                    }
                });
            };
        }
    } catch (_e) {}

    // 0. ĐỒNG BỘ CHẾ ĐỘ SÁNG / TỐI NGAY TẠI DOCUMENT_START CHO MỌI KHUNG (*.vouy.io.vn & iframe lồng)
    // Khắc phục triệt để:
    //  - Chớp trắng khi mở Radio / Blog / Tu Học ở Chế độ Tối.
    //  - Lệch chế độ Sáng / Tối giữa các tab khác tên miền (localStorage riêng từng miền) khi chuyển qua lại nhiều lần.
    (function syncSubappThemeAtDocumentStart() {
        try {
            if (typeof native.getResolvedTheme !== 'function') return;
            const resolved = native.getResolvedTheme() === 'dark' ? 'dark' : 'light';
            const isDark = resolved === 'dark';

            // Trong App Android, MainActivity quản lý trạng thái 'system'/'light'/'dark' qua SharedPreferences.
            // Luôn đồng bộ localStorage.theme = resolved để tránh FORCE_DARK_OFF làm matchMedia báo sai 'light' khi hệ thống đang Tối.
            try {
                localStorage.setItem('theme', resolved);
            } catch (_e) {}

            const root = document.documentElement;
            if (root) {
                root.classList.toggle('dark', isDark);
                root.classList.toggle('light', !isDark);
                root.setAttribute('data-theme', resolved);
                root.style.colorScheme = resolved;
                root.style.backgroundColor = isDark ? '#1E1919' : '#F9F7F2';
            }

            // Nếu người dùng bấm nút đổi Sáng/Tối trực tiếp bên trong bất kỳ ứng dụng con nào (Radio, Blog, Lịch, Niệm Kinh),
            // đồng bộ thẳng lên Native ngay lập tức mà không sợ bị lỡ nhịp postMessage.
            if (window !== window.top && typeof native.onThemeChanged === 'function') {
                window.addEventListener('message', (ev) => {
                    const d = ev && ev.data;
                    if (d && d.type === 'VOUY_THEME_CHANGE' && (d.theme === 'dark' || d.theme === 'light')) {
                        try { localStorage.setItem('theme', d.theme); } catch (_e) {}
                    }
                });
                document.addEventListener('click', (ev) => {
                    const target = ev.target && ev.target.closest
                        ? ev.target.closest('[data-blogx-theme-toggle],[data-lich-theme-toggle],[data-vouy-theme-toggle],#theme-toggle-btn,button[onclick*="toggleTheme"],button[onclick*="toggleBlogxTheme"],button[onclick*="toggleLichTheme"],button[onclick*="toggleNiemKinhTheme"]')
                        : null;
                    if (!target) return;
                    setTimeout(() => {
                        try {
                            const r = document.documentElement;
                            const nextMode = (r && (r.getAttribute('data-theme') === 'dark' || r.classList.contains('dark'))) ? 'dark' : 'light';
                            native.onThemeChanged(nextMode);
                        } catch (_e) {}
                    }, 0);
                }, false);
            }
        } catch (_e) {}
    })();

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
            const resolvedHref = anchor.href || href;
            const hasDownload = anchor.hasAttribute?.('download') || Boolean(anchor.download);
            const dlName = (anchor.getAttribute?.('download') || anchor.download || '').trim();
            if (href.startsWith('blob:') && (hasDownload || !anchor.isConnected)) {
                exportUrlToNative(href, dlName, '');
                return true;
            }
            if (href.startsWith('data:') && hasDownload) {
                exportUrlToNative(href, dlName, '');
                return true;
            }
            // Với link tải HTTP/HTTPS có gắn thuộc tính download="Tên file.mp4", gửi gợi ý tên file thật sang Native
            // để kể cả khi server không gửi Content-Disposition vẫn giữ đúng tên tệp tiếng Việt!
            if (hasDownload && dlName && /^https?:\/\//i.test(resolvedHref) && typeof native.rememberPendingDownloadName === 'function') {
                try { native.rememberPendingDownloadName(resolvedHref, dlName); } catch (_e) {}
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

    // 4. Cầu nối Bộ nhớ tạm (Clipboard readText / writeText) cho mọi ứng dụng con & iframe (*.vouy.io.vn)
    // Khắc phục triệt để hạn chế Android WebView chặn navigator.clipboard.readText() trong iframe/WebView
    if (typeof native.readClipboardText === 'function' && typeof native.requestClipboardReadAsync === 'function') {
        function makeNotAllowedError(msg) {
            try {
                return new DOMException(msg || 'Clipboard access denied', 'NotAllowedError');
            } catch (_e) {
                const err = new Error(msg || 'Clipboard access denied');
                err.name = 'NotAllowedError';
                return err;
            }
        }

        function nativeReadClipboardText() {
            return new Promise((resolve, reject) => {
                try {
                    const state = typeof native.getClipboardPermissionState === 'function'
                        ? String(native.getClipboardPermissionState() || '')
                        : 'granted';

                    if (state === 'granted') {
                        resolve(String(native.readClipboardText() || ''));
                        return;
                    }

                    const reqId = String(native.requestClipboardReadAsync() || '');
                    if (!reqId) {
                        reject(makeNotAllowedError('Không thể yêu cầu quyền bộ nhớ tạm.'));
                        return;
                    }

                    const startedAt = Date.now();
                    const timer = setInterval(() => {
                        try {
                            const raw = String(native.pollClipboardReadResult(reqId) || '');
                            if (raw) {
                                clearInterval(timer);
                                const parsed = JSON.parse(raw);
                                if (parsed && parsed.state === 'granted') {
                                    resolve(String(parsed.text || ''));
                                } else {
                                    reject(makeNotAllowedError('Người dùng chưa cấp quyền dán từ bộ nhớ tạm.'));
                                }
                                return;
                            }
                            if (Date.now() - startedAt > 60000) {
                                clearInterval(timer);
                                reject(makeNotAllowedError('Hết thời gian chờ xác nhận quyền bộ nhớ tạm.'));
                            }
                        } catch (pollErr) {
                            clearInterval(timer);
                            reject(pollErr);
                        }
                    }, 120);
                } catch (err) {
                    reject(err);
                }
            });
        }

        function nativeWriteClipboardText(text) {
            return new Promise((resolve, reject) => {
                try {
                    if (typeof native.writeClipboardText === 'function') {
                        const ok = Boolean(native.writeClipboardText(String(text == null ? '' : text)));
                        if (ok) {
                            resolve();
                            return;
                        }
                    }
                    reject(makeNotAllowedError('Không thể sao chép vào bộ nhớ tạm.'));
                } catch (err) {
                    reject(err);
                }
            });
        }

        try {
            if (window.Clipboard && window.Clipboard.prototype) {
                Object.defineProperty(window.Clipboard.prototype, 'readText', {
                    configurable: true,
                    writable: true,
                    value: nativeReadClipboardText
                });
                Object.defineProperty(window.Clipboard.prototype, 'writeText', {
                    configurable: true,
                    writable: true,
                    value: nativeWriteClipboardText
                });
            }
        } catch (_e) {}

        try {
            if (navigator.clipboard) {
                try {
                    Object.defineProperty(navigator.clipboard, 'readText', {
                        configurable: true,
                        writable: true,
                        value: nativeReadClipboardText
                    });
                    Object.defineProperty(navigator.clipboard, 'writeText', {
                        configurable: true,
                        writable: true,
                        value: nativeWriteClipboardText
                    });
                } catch (_e2) {}
            } else {
                Object.defineProperty(navigator, 'clipboard', {
                    configurable: true,
                    get() {
                        return {
                            readText: nativeReadClipboardText,
                            writeText: nativeWriteClipboardText
                        };
                    }
                });
            }
        } catch (_e) {}

        try {
            if (navigator.permissions && typeof navigator.permissions.query === 'function') {
                const origQuery = navigator.permissions.query.bind(navigator.permissions);
                navigator.permissions.query = function (desc) {
                    if (desc && (desc.name === 'clipboard-read' || desc.name === 'clipboard-write')) {
                        const st = desc.name === 'clipboard-write'
                            ? 'granted'
                            : (typeof native.getClipboardPermissionState === 'function'
                                ? String(native.getClipboardPermissionState() || 'prompt')
                                : 'granted');
                        return Promise.resolve({ state: st, onchange: null });
                    }
                    return origQuery(desc);
                };
            }
        } catch (_e) {}
    }
})();
