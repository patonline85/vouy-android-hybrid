/**
 * android-bridge.js — Cầu nối 2 chiều giữa Web Vô Úy (vouy.io.vn) và Vỏ Android Native (vn.io.vouy.app)
 *
 * Chỉ kích hoạt khi phát hiện `window.VouyNative` (chạy bên trong App Android Vô Úy).
 * Không ảnh hưởng bất kỳ tính năng nào khi mở trên trình duyệt Web/PWA thông thường.
 *
 * Chức năng:
 *  1. Gắn class `is-android-app`, đồng bộ Safe Area & ẩn nút cài đặt PWA / thanh topbar trùng.
 *  2. Đồng bộ Chế độ Sáng/Tối (`vouy:theme-change`) xuống Status Bar & Navigation Bar Android.
 *  3. Cầu nối Phát Pháp Thoại nền qua Jetpack Media3 ExoPlayer (chống phát trùng 2 tiếng).
 *  4. Cầu nối Tải Pháp Thoại Offline + hiển thị nút tải trực tiếp ở danh sách Pháp Thoại.
 *  5. Cầu nối Xuất file `blob:` chia mảnh 512KB (Chunked Blob Exporter) cho mọi công cụ Media Studio
 *     (bientapaudio, vo-uy-media-studio, vouy-studio, pic2video, phudestudio, xoalogo, pdf, nen-anh, doiten)
 *     kể cả trong iframe lồng nhau — không bao giờ crash Binder IPC 1MB.
 *  6. Cầu nối Chia sẻ Native (Android Share Sheet) & Hộp thoại Đăng nhập / Điều hướng nút Back thông minh.
 */
(function initVouyAndroidBridge() {
    if (window.__VOUY_ANDROID_BRIDGE_READY__) return;
    const native = window.VouyNative;
    if (!native) return;

    window.__VOUY_ANDROID_BRIDGE_READY__ = true;
    document.documentElement.classList.add('is-android-app');

    // =========================================================================
    // 1. CSS BỔ SUNG RIÊNG CHO APP ANDROID (GIỮ NGUYÊN 100% THIẾT KẾ VÔ ÚY)
    // =========================================================================
    const style = document.createElement('style');
    style.id = 'vouy-android-app-style';
    style.textContent = `
        html.is-android-app #btn-pwa-install,
        html.is-android-app #pwa-update-toast,
        html.is-android-app #pwa-offline-toast,
        html.is-android-app #ios-install-modal {
            display: none !important;
        }
        /* Tránh thanh trạng thái và thanh điều hướng che nội dung */
        html.is-android-app #home-theme-btn {
            top: calc(1rem + var(--android-safe-top, 0px));
        }
        html.is-android-app .home-scroll-area {
            padding-top: calc(1rem + var(--android-safe-top, 0px));
            padding-bottom: calc(5.25rem + var(--android-safe-bottom, 0px));
        }
        html.is-android-app #lotus-mini-player {
            top: calc(1rem + var(--android-safe-top, 0px));
        }
        html.is-android-app #main-content-wrapper.has-eco-topbar #lotus-mini-player {
            top: calc(3.625rem + var(--android-safe-top, 0px));
        }
        /* Nút tải Pháp Thoại gọn đẹp đồng bộ màu Đất Đỏ Vô Úy */
        .vouy-dl-btn {
            width: 30px;
            height: 30px;
            border-radius: 9999px;
            border: 1px solid rgba(140, 74, 74, 0.22);
            background: #FFFFFF;
            color: #8C4A4A;
            display: inline-flex;
            align-items: center;
            justify-content: center;
            font-size: 11px;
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
            background: rgba(140, 74, 74, 0.12);
            color: #8C4A4A;
            font-family: 'JetBrains Mono', monospace;
            font-size: 9px;
            font-weight: 700;
        }
        html[data-theme="dark"] .vouy-dl-btn {
            background: #2A2424;
            border-color: rgba(232, 220, 196, 0.2);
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
    // 2. ĐỒNG BỘ SAFE AREA & CHẾ ĐỘ SÁNG/TỐI VỚI ANDROID NATIVE
    // =========================================================================
    window.__VOUY_SET_SAFE_AREA__ = function (topPx, bottomPx) {
        const root = document.documentElement;
        root.style.setProperty('--android-safe-top', `${Math.max(0, Number(topPx) || 0)}px`);
        root.style.setProperty('--android-safe-bottom', `${Math.max(0, Number(bottomPx) || 0)}px`);
    };

    function notifyNativeTheme(mode) {
        try {
            if (typeof native.onThemeChanged === 'function') {
                native.onThemeChanged(mode === 'dark' ? 'dark' : 'light');
            }
        } catch (_e) {}
    }

    window.addEventListener('vouy:theme-change', (ev) => {
        notifyNativeTheme(ev?.detail?.theme || (document.documentElement.getAttribute('data-theme') === 'dark' ? 'dark' : 'light'));
    });

    // Báo trạng thái theme ban đầu ngay khi tải
    setTimeout(() => {
        const current = document.documentElement.getAttribute('data-theme') === 'dark' ? 'dark' : 'light';
        notifyNativeTheme(current);
    }, 50);

    // =========================================================================
    // 3. CHUNKED BLOB EXPORTER (XUẤT FILE MEDIA STUDIO 512KB/MẢNH -> MEDIASTORE)
    // =========================================================================
    const CHUNK_SIZE = 512 * 1024; // 512 KB (an toàn tuyệt đối dưới ngưỡng 1MB Binder IPC)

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
                const b64 = arrayBufferToBase64(sliceBuf);
                const ok = native.appendFileChunk(sessionId, b64);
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

    function patchWindowBlobDownloads(targetWin) {
        try {
            if (!targetWin || !targetWin.HTMLAnchorElement || targetWin.__VOUY_BLOB_HOOKED__) return;
            targetWin.__VOUY_BLOB_HOOKED__ = true;

            const AnchorProto = targetWin.HTMLAnchorElement.prototype;
            const origClick = AnchorProto.click;

            AnchorProto.click = function (...args) {
                try {
                    const href = this.getAttribute('href') || this.href || '';
                    const dlName = this.getAttribute('download') || this.download || '';
                    if (href.startsWith('blob:')) {
                        exportBlobToAndroid(href, dlName, '');
                        return;
                    }
                    if (href.startsWith('data:') && dlName) {
                        exportDataUrlToAndroid(href, dlName);
                        return;
                    }
                } catch (_e) {}
                return origClick.apply(this, args);
            };

            // Bắt luôn thẻ <a download> được người dùng chạm trực tiếp
            targetWin.document.addEventListener('click', (ev) => {
                const a = ev.target && ev.target.closest ? ev.target.closest('a[href]') : null;
                if (!a) return;
                const href = a.getAttribute('href') || a.href || '';
                const dlName = a.getAttribute('download') || a.download || '';
                if (href.startsWith('blob:')) {
                    ev.preventDefault();
                    exportBlobToAndroid(href, dlName, '');
                } else if (href.startsWith('data:') && dlName) {
                    ev.preventDefault();
                    exportDataUrlToAndroid(href, dlName);
                }
            }, true);

            // Tự động gắn hook cho các iframe lồng nhau bên trong (VD: vouy-studio.html -> studio-audio-frame)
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
            setTimeout(attachNested, 600);
        } catch (_e) {}
    }

    patchWindowBlobDownloads(window);

    // =========================================================================
    // 4. ĐỒNG BỘ CHIA SẺ NATIVE, TRẠNG THÁI STUDIO & KEEP SCREEN ON
    // =========================================================================
    const STUDIO_PAGES = [
        'vouy-studio.html',
        'bientapaudio.html',
        'vo-uy-media-studio.html',
        'pic2video.html',
        'phudestudio.html',
        'xoalogo.html',
        'pdf.html',
        'nen-anh.html',
        'doiten.html',
        'thietkeweb.html'
    ];

    function notifyWorkspaceMode(pageUrl) {
        const clean = String(pageUrl || '').toLowerCase();
        const isStudio = STUDIO_PAGES.some((p) => clean.includes(p));
        try {
            native.onWorkspaceModeChanged?.(isStudio, clean);
        } catch (_e) {}
    }

    // Lắng nghe chia sẻ từ các subdomain hệ sinh thái (*.vouy.io.vn)
    window.addEventListener('message', (ev) => {
        const data = ev && ev.data;
        if (!data || typeof data !== 'object') return;
        try {
            const host = new URL(ev.origin).hostname.toLowerCase();
            if (host !== 'vouy.io.vn' && !host.endsWith('.vouy.io.vn')) return;
        } catch (_e) { return; }

        if (data.type === 'VOUY_SHARE_REQUEST' && data.url && typeof native.shareContent === 'function') {
            native.shareContent(String(data.title || 'Vô Úy Blog'), String(data.text || ''), String(data.url));
        }

        // Cho phép radio.vouy.io.vn hoặc blog yêu cầu tải 1 bài pháp thoại về máy
        if (data.type === 'VOUY_DOWNLOAD_TRACK' && data.track && typeof native.downloadAudioTrack === 'function') {
            native.downloadAudioTrack(JSON.stringify(data.track));
        }
    });

    // =========================================================================
    // 5. TRẠNG THÁI TẢI PHÁP THOẠI & NÚT TẢI TRÊN TRANG CHỦ
    // =========================================================================
    const downloadStatusMap = {}; // trackId -> { status: 'COMPLETED'|'DOWNLOADING'|'QUEUED'|'FAILED', progress: 0..100 }
    const trackMetaMap = {}; // trackId -> track object

    function refreshAllDownloadButtons() {
        document.querySelectorAll('.vouy-dl-btn[data-track-id]').forEach((btn) => {
            const tid = btn.dataset.trackId;
            const info = downloadStatusMap[tid];
            btn.classList.remove('is-downloaded', 'is-downloading');
            if (info && info.status === 'COMPLETED') {
                btn.classList.add('is-downloaded');
                btn.title = 'Đã tải về máy — Chạm để mở thư viện';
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

    function enhanceLatestRadioList() {
        const listEl = document.getElementById('latest-radio-list');
        if (!listEl) return;

        let cachedTracks = [];
        try {
            cachedTracks = JSON.parse(localStorage.getItem('vouy_latest_radio_cache_v2') || '[]') || [];
        } catch (_e) {}

        const CMS_FILES_BASE = 'https://cms.vouy.io.vn/api/files/playlist';
        const CATEGORY_MAP = {
            'phat-phap-trong-doi-song': 'Phật Pháp trong Đời Sống',
            'phap-thoai': 'Trích Đoạn Pháp Thoại',
            'nhac-phat-giao': 'Nhạc Phật Giáo'
        };

        cachedTracks.forEach((item) => {
            if (!item || !item.id || !item.audio) return;
            trackMetaMap[item.id] = {
                id: item.id,
                title: item.title || 'Bài pháp thoại',
                category: item.category || '',
                categoryName: CATEGORY_MAP[item.category] || 'Pháp Thoại',
                audio: item.audio,
                duration: item.duration || '',
                created: item.created || '',
                audioUrl: `${CMS_FILES_BASE}/${encodeURIComponent(item.id)}/${encodeURIComponent(item.audio)}`
            };
        });

        listEl.querySelectorAll('.radio-track-item[data-track-id]').forEach((row) => {
            const tid = row.dataset.trackId;
            if (!tid || row.querySelector('.vouy-dl-btn')) return;
            const meta = trackMetaMap[tid];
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
            if (rightWrap) {
                rightWrap.prepend(dlBtn);
            } else {
                row.appendChild(dlBtn);
            }
        });

        refreshAllDownloadButtons();
    }

    // =========================================================================
    // 6. CẦU NỐI PHÁT RADIO NỀN (JETPACK MEDIA3 EXOPLAYER)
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

            // Đồng bộ trạng thái sáng lên danh sách 5 pháp thoại
            window.dispatchEvent(new CustomEvent('vouy:radio-playback-change', { detail: nativeAudioState }));

            // Nếu Native đang phát -> dừng audio trong iframe radio để không bao giờ phát chồng 2 tiếng
            if (st.isPlaying) {
                const radioFrame = document.getElementById('radio-frame');
                if (radioFrame && radioFrame.contentWindow) {
                    try {
                        radioFrame.contentWindow.postMessage({ type: 'VOUY_RADIO_CMD', cmd: 'stop' }, '*');
                    } catch (_e) {}
                }
            }
        } catch (_e) {}
    };

    // Ghi đè nhẹ VouyLotusPlayer khi DOM sẵn sàng để chuyển phát âm thanh sang Media3 Native Service
    function hookLotusPlayerToNative() {
        const player = window.VouyLotusPlayer;
        if (!player || player.__VOUY_NATIVE_HOOKED__ || typeof native.playAudioTrack !== 'function') return;
        player.__VOUY_NATIVE_HOOKED__ = true;

        const origToggleLocal = player.toggleLocalTrack;
        const origPlayLocal = player.playLocalTrack;

        player.playLocalTrack = function (track, playlist) {
            if (track && track.audioUrl) {
                try {
                    const radioFrame = document.getElementById('radio-frame');
                    if (radioFrame && radioFrame.contentWindow) {
                        radioFrame.contentWindow.postMessage({ type: 'VOUY_RADIO_CMD', cmd: 'stop' }, '*');
                    }
                    native.playAudioTrack(JSON.stringify(track), JSON.stringify(Array.isArray(playlist) ? playlist : [track]));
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
            if (track && track.audioUrl) {
                return player.playLocalTrack(track, playlist);
            }
            return origToggleLocal ? origToggleLocal(track, playlist) : false;
        };

        // Đánh dấu bài đang phát trong danh sách trang chủ theo trạng thái từ Media3
        const origGetState = player.getPlaybackState;
        player.getPlaybackState = function () {
            if (nativeAudioState.hasTrack) {
                return Object.assign({ activeSource: 'native' }, nativeAudioState);
            }
            return origGetState ? origGetState() : nativeAudioState;
        };
    }

    // =========================================================================
    // 7. ĐIỀU HƯỚNG TỪ NATIVE BOTTOM BAR & NÚT BACK THÔNG MINH
    // =========================================================================
    window.__VOUY_NAVIGATE_FROM_NATIVE__ = function (action, url, title) {
        try {
            if (action === 'home') {
                notifyWorkspaceMode('home');
                if (typeof showHomeView === 'function') showHomeView();
                return true;
            }
            if (action === 'eco' && url) {
                notifyWorkspaceMode(url);
                if (typeof openEcosystemApp === 'function') {
                    openEcosystemApp(null, url, title || 'Vô Úy', 'fa-spa', '');
                    return true;
                }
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
            if (action === 'open_login') {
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

    window.__VOUY_GET_AUTH_STATE__ = function () {
        const loggedIn = !document.body.classList.contains('is-guest');
        const email = localStorage.getItem('savedEmail') || '';
        const role = localStorage.getItem('savedRole') || '';
        return JSON.stringify({ loggedIn, email, role });
    };

    // Đồng bộ lịch LPĐSHV đã cache sang Android để lên lịch nhắc Mùng 1 / Rằm / Ngày Vía offline
    function syncLpdshvCalendarToNative() {
        try {
            const raw = localStorage.getItem('vouy_lpdshv_gist_cache_v1');
            if (raw && typeof native.syncLunarCalendarData === 'function') {
                native.syncLunarCalendarData(raw);
            }
        } catch (_e) {}
    }

    // Xử lý nút Back Android theo đúng thứ tự ưu tiên: Modal -> Sidebar -> Iframe -> Trang Chủ
    window.__VOUY_HANDLE_ANDROID_BACK__ = function () {
        try {
            // 1. Đóng các modal đang mở
            const modalIds = ['login-modal', 'register-modal', 'weather-search-modal', 'admin-password-modal'];
            for (const id of modalIds) {
                const el = document.getElementById(id);
                if (el && !el.classList.contains('hidden')) {
                    el.classList.add('hidden');
                    return true;
                }
            }

            // 2. Đóng Sidebar nếu đang mở
            const sidebar = document.getElementById('sidebar');
            if (sidebar && !sidebar.classList.contains('-translate-x-full')) {
                if (typeof closeSidebar === 'function') closeSidebar();
                return true;
            }

            // 3. Nếu đang mở trang con / hệ sinh thái (homeView đang ẩn) -> quay về Trang Chủ
            const homeView = document.getElementById('home-view');
            if (homeView && homeView.classList.contains('hidden')) {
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
    // 8. KHỞI ĐỘNG & THEO DÕI DOM / IFRAME
    // =========================================================================
    function onReady() {
        hookLotusPlayerToNative();
        enhanceLatestRadioList();
        syncLpdshvCalendarToNative();

        // Yêu cầu Native gửi lại danh sách bài đã tải để cập nhật icon ✓
        try { native.requestDownloadStates?.(); } catch (_e) {}

        // Theo dõi danh sách 5 bài pháp thoại khi tải lại từ mạng
        const listEl = document.getElementById('latest-radio-list');
        if (listEl && typeof MutationObserver !== 'undefined') {
            new MutationObserver(() => enhanceLatestRadioList()).observe(listEl, { childList: true });
        }

        // Gắn hook xuất file blob cho #content-frame mỗi khi mở công cụ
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

        // Flush cookie sau khi đăng nhập/đăng xuất thành công (theo dõi thay đổi class is-guest trên body)
        if (typeof MutationObserver !== 'undefined') {
            new MutationObserver(() => {
                const loggedIn = !document.body.classList.contains('is-guest');
                try {
                    native.onAuthStateChanged?.(loggedIn, localStorage.getItem('savedEmail') || '', localStorage.getItem('savedRole') || '');
                } catch (_e) {}
            }).observe(document.body, { attributes: true, attributeFilter: ['class'] });
        }

        // Đồng bộ lịch LPĐSHV lại sau 4 giây (sau khi fetch từ GitHub Gist xong)
        setTimeout(syncLpdshvCalendarToNative, 4000);
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', onReady, { once: true });
    } else {
        onReady();
    }
})();
