/**
 * android-bridge.js (v2.0) — Cầu nối 2 chiều chuẩn hóa giữa Web Vô Úy và Vỏ Android Native (vn.io.vouy.app)
 *
 * Nâng cấp toàn diện v2.0:
 *  - A1/B9: Gỡ padding-bottom dư 5.25rem, ẩn #lotus-mini-player trùng (chỉ giữ 1 trình phát duy nhất).
 *  - A4: Thêm nút "📍 Vị trí hiện tại" trong ô tìm thời tiết gọi GPS Native.
 *  - A5: Đọc trực tiếp metadata bài Pháp Thoại từ DOM dataset (hoạt động ngay lần mở đầu tiên) + bắt VOUY_DOWNLOAD_TRACK từ Radio.
 *  - A6: Gửi tín hiệu onBridgeReady() để xả hàng đợi điều hướng Tab / Deep Link ngay lập tức.
 *  - B1: Đồng bộ 1 nguồn phát duy nhất (Media3 Native) giữa Trang Chủ và Radio iframe.
 *  - B2: Bóc tách đúng JSON { ts, text } của lịch LPĐSHV trước khi gửi sang Android nhắc lịch.
 *  - B6/B18: Bắt cả Anchor.click() lẫn Anchor.dispatchEvent() (FileSaver.js) + expose __VOUY_EXPORT_BLOB__.
 *  - B14/B16/B17: Hỗ trợ lùi lịch sử bên trong iframe, đồng bộ BottomNav khi đổi route, thoát Studio mượt.
 */
(function initVouyAndroidBridge() {
    if (window.__VOUY_ANDROID_BRIDGE_READY__) return;
    const native = window.VouyNative;
    if (!native) return;

    window.__VOUY_ANDROID_BRIDGE_READY__ = true;
    document.documentElement.classList.add('is-android-app');

    // =========================================================================
    // 1. CSS TỐI ƯU RIÊNG CHO APP ANDROID (SẠCH, GỌN, GIỮ NGUYÊN THIẾT KẾ VÔ ÚY)
    // =========================================================================
    const style = document.createElement('style');
    style.id = 'vouy-android-app-style';
    style.textContent = `
        html.is-android-app #btn-pwa-install,
        html.is-android-app #pwa-update-toast,
        html.is-android-app #pwa-offline-toast,
        html.is-android-app #ios-install-modal,
        html.is-android-app #lotus-mini-player,
        html.is-android-app #eco-topbar,
        html.is-android-app #assistive-btn {
            display: none !important;
        }
        html.is-android-app #home-theme-btn {
            top: calc(0.85rem + var(--android-safe-top, 0px));
        }
        html.is-android-app .home-scroll-area {
            padding-top: calc(0.85rem + var(--android-safe-top, 0px));
            padding-bottom: calc(1.25rem + var(--android-safe-bottom, 0px));
        }
        /* Nút tải Pháp Thoại gọn đẹp đồng bộ tông Đỏ Đất Vô Úy */
        .vouy-dl-btn {
            width: 32px;
            height: 32px;
            border-radius: 9999px;
            border: 1px solid rgba(140, 74, 74, 0.25);
            background: #FFFFFF;
            color: #8C4A4A;
            display: inline-flex;
            align-items: center;
            justify-content: center;
            font-size: 11.5px;
            cursor: pointer;
            flex-shrink: 0;
            transition: all 0.18s ease;
        }
        .vouy-dl-btn:active { transform: scale(0.9); }
        .vouy-dl-btn.is-downloaded {
            background: rgba(22, 163, 74, 0.12);
            border-color: rgba(22, 163, 74, 0.35);
            color: #15803D;
        }
        .vouy-dl-btn.is-downloading {
            background: rgba(140, 74, 74, 0.14);
            color: #8C4A4A;
            font-family: 'JetBrains Mono', monospace;
            font-size: 9px;
            font-weight: 700;
        }
        html[data-theme="dark"] .vouy-dl-btn {
            background: #2A2424;
            border-color: rgba(232, 220, 196, 0.22);
            color: #D49090;
        }
        html[data-theme="dark"] .vouy-dl-btn.is-downloaded {
            background: rgba(74, 222, 128, 0.14);
            border-color: rgba(74, 222, 128, 0.35);
            color: #4ADE80;
        }
    `;
    (document.head || document.documentElement).appendChild(style);

    // =========================================================================
    // 2. ĐỒNG BỘ SAFE AREA & CHẾ ĐỘ SÁNG/TỐI (KHÔNG TẢI LẠI ACTIVITY)
    // =========================================================================
    window.__VOUY_SET_SAFE_AREA__ = function (topPx, bottomPx) {
        const root = document.documentElement;
        root.style.setProperty('--android-safe-top', `${Math.max(0, Number(topPx) || 0)}px`);
        root.style.setProperty('--android-safe-bottom', `${Math.max(0, Number(bottomPx) || 0)}px`);
    };

    function notifyNativeTheme(mode) {
        try {
            native.onThemeChanged?.(mode === 'dark' ? 'dark' : 'light');
        } catch (_e) {}
    }

    window.addEventListener('vouy:theme-change', (ev) => {
        notifyNativeTheme(ev?.detail?.theme || (document.documentElement.getAttribute('data-theme') === 'dark' ? 'dark' : 'light'));
    });

    setTimeout(() => {
        const current = document.documentElement.getAttribute('data-theme') === 'dark' ? 'dark' : 'light';
        notifyNativeTheme(current);
    }, 30);

    // =========================================================================
    // 3. CHUNKED BLOB EXPORTER (512KB/MẢNH -> MEDIASTORE, HỖ TRỢ FILESAVER.JS)
    // =========================================================================
    const CHUNK_SIZE = 512 * 1024;

    function arrayBufferToBase64(buffer) {
        const bytes = new Uint8Array(buffer);
        const step = 0x8000;
        const parts = [];
        for (let i = 0; i < bytes.length; i += step) {
            parts.push(String.fromCharCode.apply(null, bytes.subarray(i, i + step)));
        }
        return btoa(parts.join(''));
    }

    async function exportBlobToAndroid(blobUrl, suggestedName, mimeHint) {
        if (typeof native.beginSaveFile !== 'function') return false;
        let sessionId = '';
        try {
            const response = await fetch(blobUrl);
            const blob = await response.blob();
            const mime = mimeHint || blob.type || 'application/octet-stream';
            const fileName = (suggestedName && String(suggestedName).trim())
                ? String(suggestedName).trim()
                : `vouy-export-${Date.now()}`;

            sessionId = native.beginSaveFile(fileName, mime, Number(blob.size) || 0);
            if (!sessionId) return false;

            const total = blob.size;
            let offset = 0;
            while (offset < total) {
                const end = Math.min(offset + CHUNK_SIZE, total);
                const sliceBuf = await blob.slice(offset, end).arrayBuffer();
                const ok = native.appendFileChunk(sessionId, arrayBufferToBase64(sliceBuf));
                if (!ok) {
                    native.cancelSaveFile?.(sessionId);
                    return false;
                }
                offset = end;
            }
            native.commitSaveFile(sessionId);
            return true;
        } catch (err) {
            console.error('[VouyAndroidBridge] Lỗi xuất file blob:', err);
            if (sessionId) {
                try { native.cancelSaveFile?.(sessionId); } catch (_e) {}
            }
            return false;
        }
    }

    async function exportDataUrlToAndroid(dataUrl, suggestedName) {
        try {
            const res = await fetch(dataUrl);
            const blob = await res.blob();
            const objUrl = URL.createObjectURL(blob);
            try {
                return await exportBlobToAndroid(objUrl, suggestedName, blob.type);
            } finally {
                URL.revokeObjectURL(objUrl);
            }
        } catch (err) {
            console.error('[VouyAndroidBridge] Lỗi xuất data URL:', err);
            return false;
        }
    }

    // Cho phép Android DownloadListener gọi ngược khi bắt gặp blob: URL từ bất kỳ thư viện nào
    window.__VOUY_EXPORT_BLOB__ = function (blobUrl, suggestedName, mimeType) {
        if (!blobUrl) return false;
        if (String(blobUrl).startsWith('data:')) {
            exportDataUrlToAndroid(blobUrl, suggestedName);
            return true;
        }
        exportBlobToAndroid(blobUrl, suggestedName, mimeType);
        return true;
    };

    function interceptAnchorDownload(anchor) {
        try {
            const href = anchor.getAttribute?.('href') || anchor.href || '';
            const dlName = anchor.getAttribute?.('download') || anchor.download || '';
            if (href.startsWith('blob:')) {
                exportBlobToAndroid(href, dlName, '');
                return true;
            }
            if (href.startsWith('data:') && dlName) {
                exportDataUrlToAndroid(href, dlName);
                return true;
            }
        } catch (_e) {}
        return false;
    }

    function patchWindowBlobDownloads(targetWin) {
        try {
            if (!targetWin || !targetWin.HTMLAnchorElement || targetWin.__VOUY_BLOB_HOOKED__) return;
            targetWin.__VOUY_BLOB_HOOKED__ = true;

            const AnchorProto = targetWin.HTMLAnchorElement.prototype;
            const origClick = AnchorProto.click;
            AnchorProto.click = function (...args) {
                if (interceptAnchorDownload(this)) return;
                return origClick.apply(this, args);
            };

            // Bắt cả FileSaver.js (dùng dispatchEvent(new MouseEvent('click')))
            const origDispatch = AnchorProto.dispatchEvent;
            if (typeof origDispatch === 'function') {
                AnchorProto.dispatchEvent = function (ev) {
                    if (ev && ev.type === 'click' && interceptAnchorDownload(this)) {
                        return true;
                    }
                    return origDispatch.call(this, ev);
                };
            }

            targetWin.document.addEventListener('click', (ev) => {
                const a = ev.target && ev.target.closest ? ev.target.closest('a[href]') : null;
                if (!a) return;
                if (interceptAnchorDownload(a)) {
                    ev.preventDefault();
                }
            }, true);

            const attachNested = () => {
                targetWin.document.querySelectorAll('iframe').forEach((subFrame) => {
                    if (subFrame.__VOUY_NESTED_WATCHED__) return;
                    subFrame.__VOUY_NESTED_WATCHED__ = true;
                    subFrame.addEventListener('load', () => {
                        try {
                            if (subFrame.contentWindow && subFrame.contentWindow.location.origin === window.location.origin) {
                                patchWindowBlobDownloads(subFrame.contentWindow);
                            }
                        } catch (_e) {}
                    });
                });
            };
            attachNested();
            setTimeout(attachNested, 700);
        } catch (_e) {}
    }

    patchWindowBlobDownloads(window);

    // =========================================================================
    // 4. ĐỊNH VỊ GPS CHO WIDGET THỜI TIẾT (A4)
    // =========================================================================
    window.__VOUY_ON_NATIVE_LOCATION__ = async function (lat, lon) {
        try {
            let cityName = 'Vị trí hiện tại';
            try {
                const res = await fetch(`https://nominatim.openstreetmap.org/reverse?lat=${lat}&lon=${lon}&format=json&accept-language=vi`);
                if (res.ok) {
                    const data = await res.json();
                    const addr = data.address || {};
                    cityName = addr.city || addr.town || addr.county || addr.state || cityName;
                }
            } catch (_e) {}

            if (typeof window.__VOUY_SET_WEATHER_LOCATION__ === 'function') {
                window.__VOUY_SET_WEATHER_LOCATION__(lat, lon, cityName);
            }
            const modal = document.getElementById('weather-search-modal');
            if (modal) {
                modal.classList.add('hidden');
                modal.classList.remove('flex');
            }
        } catch (_e) {}
    };

    function injectGpsWeatherButton() {
        const modal = document.getElementById('weather-search-modal');
        if (!modal || document.getElementById('vouy-gps-loc-btn') || typeof native.requestCurrentLocation !== 'function') return;
        const quickContainer = modal.querySelector('.quick-city-btn')?.parentElement;
        if (!quickContainer) return;

        const btn = document.createElement('button');
        btn.type = 'button';
        btn.id = 'vouy-gps-loc-btn';
        btn.className = 'text-[11px] px-2.5 py-1 rounded-full bg-clay text-white font-semibold shadow-sm active:scale-95 transition-all cursor-pointer flex items-center gap-1';
        btn.innerHTML = '<i class="fa-solid fa-location-crosshairs"></i><span>Vị trí của tôi</span>';
        btn.addEventListener('click', () => {
            btn.innerHTML = '<i class="fa-solid fa-spinner fa-spin"></i><span>Đang định vị...</span>';
            try { native.requestCurrentLocation(); } catch (_e) {}
            setTimeout(() => {
                btn.innerHTML = '<i class="fa-solid fa-location-crosshairs"></i><span>Vị trí của tôi</span>';
            }, 3500);
        });
        quickContainer.prepend(btn);
    }

    // =========================================================================
    // 5. TRẠNG THÁI STUDIO, ROUTE SYNC & CẦU NỐI POSTMESSAGE VỚI SUBDOMAINS
    // =========================================================================
    const STUDIO_PAGES = [
        'vouy-studio.html', 'bientapaudio.html', 'vo-uy-media-studio.html',
        'pic2video.html', 'phudestudio.html', 'xoalogo.html',
        'pdf.html', 'nen-anh.html', 'doiten.html', 'thietkeweb.html'
    ];

    function notifyWorkspaceMode(pageUrl) {
        const clean = String(pageUrl || '').toLowerCase();
        const isStudio = STUDIO_PAGES.some((p) => clean.includes(p));
        try { native.onWorkspaceModeChanged?.(isStudio, clean); } catch (_e) {}
    }

    window.addEventListener('vouy:route-change', (ev) => {
        const detail = ev?.detail || {};
        notifyWorkspaceMode(detail.url || detail.mode || 'home');
        try {
            native.onRouteChanged?.(String(detail.host || 'vouy.io.vn'), String(detail.mode || 'home'));
        } catch (_e) {}
    });

    window.addEventListener('message', (ev) => {
        const data = ev && ev.data;
        if (!data || typeof data !== 'object') return;
        try {
            const host = new URL(ev.origin).hostname.toLowerCase();
            if (host !== 'vouy.io.vn' && !host.endsWith('.vouy.io.vn')) return;
        } catch (_e) { return; }

        if (data.type === 'VOUY_HOST_PING') {
            try {
                ev.source?.postMessage({
                    type: 'VOUY_HOST_PONG',
                    isAndroidNative: true,
                    state: nativeAudioState
                }, ev.origin);
            } catch (_e) {}
        }

        if (data.type === 'VOUY_SHARE_REQUEST' && data.url) {
            try { native.shareContent?.(String(data.title || 'Vô Úy Blog'), String(data.text || ''), String(data.url)); } catch (_e) {}
        }

        if (data.type === 'VOUY_DOWNLOAD_TRACK' && data.track) {
            try { native.downloadAudioTrack?.(JSON.stringify(data.track)); } catch (_e) {}
        }

        // Bảo vệ tuyệt đối không phát chồng 2 tiếng nếu iframe Radio tự phát
        if (data.type === 'VOUY_RADIO_STATE' && data.isPlaying && nativeAudioState.isPlaying) {
            try { native.pauseAudioPlayback?.(); } catch (_e) {}
        }
    });

    // =========================================================================
    // 6. NÚT TẢI PHÁP THOẠI TRÊN TRANG CHỦ (ĐỌC TRỰC TIẾP TỪ DOM DATASET - A5)
    // =========================================================================
    const downloadStatusMap = {};

    function refreshAllDownloadButtons() {
        document.querySelectorAll('.vouy-dl-btn[data-track-id]').forEach((btn) => {
            const tid = btn.dataset.trackId;
            const info = downloadStatusMap[tid];
            btn.classList.remove('is-downloaded', 'is-downloading');
            if (info && info.status === 'COMPLETED') {
                btn.classList.add('is-downloaded');
                btn.title = 'Đã tải về máy — Chạm để mở Thư viện';
                btn.innerHTML = '<i class="fa-solid fa-check"></i>';
            } else if (info && (info.status === 'DOWNLOADING' || info.status === 'QUEUED')) {
                btn.classList.add('is-downloading');
                btn.title = `Đang tải (${info.progress || 0}%)`;
                btn.textContent = `${info.progress || 0}%`;
            } else {
                btn.title = 'Tải Pháp Thoại nghe ngoại tuyến';
                btn.innerHTML = '<i class="fa-solid fa-download"></i>';
            }
        });
    }

    window.__VOUY_ON_DOWNLOAD_STATE__ = function (jsonPayload) {
        try {
            const list = typeof jsonPayload === 'string' ? JSON.parse(jsonPayload) : jsonPayload;
            if (Array.isArray(list)) {
                Object.keys(downloadStatusMap).forEach((k) => delete downloadStatusMap[k]);
                list.forEach((item) => {
                    if (item && item.id) {
                        downloadStatusMap[item.id] = {
                            status: item.status || 'COMPLETED',
                            progress: Number(item.progress) || (item.status === 'COMPLETED' ? 100 : 0)
                        };
                    }
                });
            } else if (list && list.id) {
                if (list.status === 'DELETED') {
                    delete downloadStatusMap[list.id];
                } else {
                    downloadStatusMap[list.id] = {
                        status: list.status || 'DOWNLOADING',
                        progress: Number(list.progress) || 0
                    };
                }
            }
            refreshAllDownloadButtons();
        } catch (_e) {}
    };

    function extractTrackMetaFromRow(row) {
        const tid = row.dataset.trackId || '';
        if (!tid) return null;
        if (row.dataset.audioUrl) {
            return {
                id: tid,
                title: row.dataset.title || row.title || 'Bài Pháp Thoại',
                category: row.dataset.category || '',
                categoryName: row.dataset.categoryName || 'Pháp Thoại',
                duration: row.dataset.duration || '',
                created: row.dataset.created || '',
                audioUrl: row.dataset.audioUrl
            };
        }
        // Fallback từ localStorage nếu trang chủ đang dùng phiên bản HTML cũ hơn
        try {
            const cached = JSON.parse(localStorage.getItem('vouy_latest_radio_cache_v2') || '[]') || [];
            const item = cached.find((x) => x && x.id === tid);
            if (item && item.audio) {
                return {
                    id: item.id,
                    title: item.title || 'Bài Pháp Thoại',
                    category: item.category || '',
                    categoryName: item.categoryName || 'Pháp Thoại',
                    duration: item.duration || '',
                    created: item.created || '',
                    audioUrl: `https://cms.vouy.io.vn/api/files/playlist/${encodeURIComponent(item.id)}/${encodeURIComponent(item.audio)}`
                };
            }
        } catch (_e) {}
        return null;
    }

    function enhanceLatestRadioList() {
        const listEl = document.getElementById('latest-radio-list');
        if (!listEl) return;

        listEl.querySelectorAll('.radio-track-item[data-track-id]').forEach((row) => {
            const tid = row.dataset.trackId;
            if (!tid || row.querySelector('.vouy-dl-btn')) return;
            const meta = extractTrackMetaFromRow(row);
            if (!meta || !meta.audioUrl) return;

            const dlBtn = document.createElement('button');
            dlBtn.type = 'button';
            dlBtn.className = 'vouy-dl-btn';
            dlBtn.dataset.trackId = tid;
            dlBtn.innerHTML = '<i class="fa-solid fa-download"></i>';
            dlBtn.addEventListener('click', (e) => {
                e.preventDefault();
                e.stopPropagation();
                const current = downloadStatusMap[tid];
                if (current && current.status === 'COMPLETED') {
                    native.openDownloadsTab?.();
                } else {
                    native.downloadAudioTrack?.(JSON.stringify(meta));
                }
            });

            const rightWrap = row.lastElementChild;
            if (rightWrap) rightWrap.prepend(dlBtn);
            else row.appendChild(dlBtn);
        });

        refreshAllDownloadButtons();
    }

    // =========================================================================
    // 7. CẦU NỐI PHÁT RADIO NỀN (JETPACK MEDIA3 EXOPLAYER - 1 NGUỒN PHÁT DUY NHẤT)
    // =========================================================================
    let nativeAudioState = {
        hasTrack: false,
        isPlaying: false,
        trackId: '',
        title: '',
        categoryName: 'Radio Vô Úy',
        currentTime: 0,
        duration: 0
    };

    window.__VOUY_ON_NATIVE_AUDIO_STATE__ = function (jsonState) {
        try {
            const st = typeof jsonState === 'string' ? JSON.parse(jsonState) : jsonState;
            if (!st || typeof st !== 'object') return;
            nativeAudioState = Object.assign(nativeAudioState, st);
            window.dispatchEvent(new CustomEvent('vouy:radio-playback-change', { detail: nativeAudioState }));

            const radioFrame = document.getElementById('radio-frame');
            if (radioFrame && radioFrame.contentWindow) {
                try {
                    if (st.isPlaying) {
                        radioFrame.contentWindow.postMessage({ type: 'VOUY_RADIO_CMD', cmd: 'stop' }, '*');
                    }
                    radioFrame.contentWindow.postMessage({ type: 'VOUY_NATIVE_AUDIO_STATE', state: nativeAudioState }, '*');
                } catch (_e) {}
            }
        } catch (_e) {}
    };

    function hookLotusPlayerToNative() {
        const player = window.VouyLotusPlayer;
        if (!player || player.__VOUY_NATIVE_HOOKED__ || typeof native.playAudioTrack !== 'function') return;
        player.__VOUY_NATIVE_HOOKED__ = true;

        const origToggleLocal = player.toggleLocalTrack;
        const origPlayLocal = player.playLocalTrack;

        player.playLocalTrack = function (track, playlist) {
            if (track && (track.audioUrl || track.url)) {
                try {
                    const normalized = Object.assign({}, track, { audioUrl: track.audioUrl || track.url });
                    const normList = (Array.isArray(playlist) && playlist.length ? playlist : [normalized]).map((t) =>
                        Object.assign({}, t, { audioUrl: t.audioUrl || t.url || '' })
                    );
                    const radioFrame = document.getElementById('radio-frame');
                    if (radioFrame && radioFrame.contentWindow) {
                        radioFrame.contentWindow.postMessage({ type: 'VOUY_RADIO_CMD', cmd: 'stop' }, '*');
                    }
                    native.playAudioTrack(JSON.stringify(normalized), JSON.stringify(normList));
                    return true;
                } catch (_e) {}
            }
            return origPlayLocal ? origPlayLocal(track, playlist) : false;
        };

        player.toggleLocalTrack = function (track, playlist) {
            if (track && track.id && nativeAudioState.hasTrack && nativeAudioState.trackId === track.id) {
                try {
                    native.toggleAudioPlayback?.();
                    return true;
                } catch (_e) {}
            }
            if (track && (track.audioUrl || track.url)) {
                return player.playLocalTrack(track, playlist);
            }
            return origToggleLocal ? origToggleLocal(track, playlist) : false;
        };

        const origGetState = player.getPlaybackState;
        player.getPlaybackState = function () {
            if (nativeAudioState.hasTrack) {
                return Object.assign({ activeSource: 'native' }, nativeAudioState);
            }
            return origGetState ? origGetState() : nativeAudioState;
        };
    }

    // =========================================================================
    // 8. ĐIỀU HƯỚNG TỪ NATIVE BOTTOM BAR & NÚT BACK THÔNG MINH (B14, B15)
    // =========================================================================
    window.__VOUY_NAVIGATE_FROM_NATIVE__ = function (action, url, title) {
        try {
            if (action === 'home') {
                notifyWorkspaceMode('home');
                if (typeof showHomeView === 'function') showHomeView();
                const scroller = document.querySelector('.home-scroll-area');
                if (scroller) scroller.scrollTo({ top: 0, behavior: 'smooth' });
                return true;
            }
            if (action === 'eco' && url) {
                notifyWorkspaceMode(url);
                if (typeof openEcosystemApp === 'function') {
                    openEcosystemApp(null, url, title || 'Vô Úy', 'fa-spa', '');
                    return true;
                }
            }
            if (action === 'eco_reload' && url) {
                const frame = url.includes('radio.vouy.io.vn')
                    ? document.getElementById('radio-frame')
                    : document.getElementById('content-frame');
                if (frame) frame.src = url;
                return true;
            }
            if (action === 'tool' && url) {
                notifyWorkspaceMode(url);
                if (typeof openToolPage === 'function') {
                    openToolPage(url);
                    return true;
                }
            }
            if (action === 'open_sidebar') {
                if (typeof openSidebar === 'function' && !document.body.classList.contains('is-guest')) {
                    openSidebar();
                    return true;
                }
                const loginModal = document.getElementById('login-modal');
                if (loginModal) {
                    loginModal.classList.remove('hidden');
                    return true;
                }
            }
            if (action === 'toggle_theme') {
                if (typeof window.toggleVouyTheme === 'function') {
                    window.toggleVouyTheme();
                    return true;
                }
            }
        } catch (err) {
            console.error('[VouyAndroidBridge] Navigation error:', err);
        }
        return false;
    };

    // Gọi mở Menu Sidebar của Vô Úy khi vuốt từ trái sang phải (chỉ mở khi đã đăng nhập)
    window.__VOUY_OPEN_SIDEBAR_IF_LOGGED_IN__ = function () {
        try {
            if (document.body.classList.contains('is-guest')) return false;
            const sidebar = document.getElementById('sidebar');
            if (!sidebar) return false;
            if (sidebar.classList.contains('-translate-x-full') && typeof openSidebar === 'function') {
                openSidebar();
                return true;
            }
        } catch (_e) {}
        return false;
    };

    // Hỗ trợ vuốt trái -> phải để mở Sidebar & vuốt phải -> trái để đóng Sidebar mượt mà
    (function initSwipeSidebarGestures() {
        let sx = 0, sy = 0, tracking = false, closing = false;
        document.addEventListener('touchstart', (e) => {
            if (!e.touches || e.touches.length !== 1) return;
            const t = e.touches[0];
            sx = t.clientX;
            sy = t.clientY;
            const sidebar = document.getElementById('sidebar');
            const isOpen = sidebar && !sidebar.classList.contains('-translate-x-full');
            if (isOpen) {
                closing = true;
                tracking = false;
            } else if (sx <= 96 && !document.body.classList.contains('is-guest')) {
                tracking = true;
                closing = false;
            } else {
                tracking = false;
                closing = false;
            }
        }, { passive: true });

        document.addEventListener('touchend', (e) => {
            if ((!tracking && !closing) || !e.changedTouches || e.changedTouches.length !== 1) return;
            const t = e.changedTouches[0];
            const dx = t.clientX - sx;
            const dy = Math.abs(t.clientY - sy);
            if (tracking && dx > 64 && dx > dy * 1.6) {
                window.__VOUY_OPEN_SIDEBAR_IF_LOGGED_IN__();
            } else if (closing && dx < -55 && Math.abs(dx) > dy * 1.5) {
                if (typeof closeSidebar === 'function') closeSidebar();
            }
            tracking = false;
            closing = false;
        }, { passive: true });
    })();

    // B2: Bóc tách chính xác trường `text` từ JSON `{ ts, text }` của lịch LPĐSHV
    function syncLpdshvCalendarToNative() {
        try {
            const raw = localStorage.getItem('vouy_lpdshv_gist_cache_v1');
            if (!raw || typeof native.syncLunarCalendarData !== 'function') return;
            let textToSync = raw;
            try {
                const parsed = JSON.parse(raw);
                if (parsed && typeof parsed.text === 'string' && parsed.text.length > 30) {
                    textToSync = parsed.text;
                }
            } catch (_e) {}
            if (textToSync && textToSync.length > 30) {
                native.syncLunarCalendarData(textToSync);
            }
        } catch (_e) {}
    }

    window.__VOUY_HANDLE_ANDROID_BACK__ = function () {
        try {
            const modalIds = ['login-modal', 'register-modal', 'weather-search-modal', 'admin-password-modal'];
            for (const id of modalIds) {
                const el = document.getElementById(id);
                if (el && !el.classList.contains('hidden')) {
                    el.classList.add('hidden');
                    el.classList.remove('flex');
                    return true;
                }
            }

            const sidebar = document.getElementById('sidebar');
            if (sidebar && !sidebar.classList.contains('-translate-x-full')) {
                if (typeof closeSidebar === 'function') closeSidebar();
                return true;
            }

            // B14: Nếu trang trong iframe cùng nguồn có lịch sử nội bộ -> lùi trước khi về Trang Chủ
            const homeView = document.getElementById('home-view');
            if (homeView && homeView.classList.contains('hidden')) {
                const contentFrame = document.getElementById('content-frame');
                if (contentFrame && !contentFrame.classList.contains('hidden')) {
                    try {
                        if (contentFrame.contentWindow && contentFrame.contentWindow.history.length > 1 && contentFrame.contentWindow.location.origin === window.location.origin) {
                            contentFrame.contentWindow.history.back();
                            return true;
                        }
                    } catch (_e) {}
                }
                notifyWorkspaceMode('home');
                if (typeof showHomeView === 'function') {
                    showHomeView();
                    return true;
                }
            }
        } catch (_e) {}
        return false;
    };

    // =========================================================================
    // 9. KHỞI ĐỘNG & THÔNG BÁO SẴN SÀNG SANG NATIVE
    // =========================================================================
    function onReady() {
        hookLotusPlayerToNative();
        enhanceLatestRadioList();
        injectGpsWeatherButton();
        syncLpdshvCalendarToNative();

        try { native.onBridgeReady?.(); } catch (_e) {}
        try { native.requestDownloadStates?.(); } catch (_e) {}

        const listEl = document.getElementById('latest-radio-list');
        if (listEl && typeof MutationObserver !== 'undefined') {
            new MutationObserver(() => {
                enhanceLatestRadioList();
            }).observe(listEl, { childList: true });
        }

        const contentFrame = document.getElementById('content-frame');
        if (contentFrame) {
            contentFrame.addEventListener('load', () => {
                try {
                    const src = contentFrame.src || '';
                    notifyWorkspaceMode(src);
                    if (contentFrame.contentWindow && contentFrame.contentWindow.location.origin === window.location.origin) {
                        patchWindowBlobDownloads(contentFrame.contentWindow);
                    }
                } catch (_e) {}
            });
        }

        if (typeof MutationObserver !== 'undefined') {
            new MutationObserver(() => {
                const loggedIn = !document.body.classList.contains('is-guest');
                try {
                    native.onAuthStateChanged?.(loggedIn, localStorage.getItem('savedEmail') || '', localStorage.getItem('savedRole') || '');
                } catch (_e) {}
            }).observe(document.body, { attributes: true, attributeFilter: ['class'] });
        }

        setTimeout(() => {
            enhanceLatestRadioList();
            syncLpdshvCalendarToNative();
        }, 3500);
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', onReady, { once: true });
    } else {
        onReady();
    }
})();
