/**
 * android-bridge.js (v2.1) — Cầu nối 2 chiều chuẩn hóa giữa Web Vô Úy và Vỏ Android Native (vn.io.vouy.app)
 *
 * Khắc phục triệt để trong v2.1:
 *  - Bug 1 & 5: Chặn tuyệt đối chạy trong iframe con / about:blank (`if (window !== window.top) return;`)
 *    và xóa `setTimeout(..., 30)` gây nhảy nhầm sang Chế độ Sáng khi bấm Trang Chủ!
 *  - Bug 3: Cầu nối điều khiển Media3 2 chiều hoàn chỉnh (`VOUY_NATIVE_AUDIO_CMD` <-> `VOUY_NATIVE_AUDIO_STATE`)
 *    đồng bộ liền mạch giữa Trang Chủ, Radio, Blog và Thư Viện trên DUY NHẤT 1 trình phát Jetpack Media3.
 *  - Bug 8: Gửi trạng thái đăng nhập & trạng thái mở Sidebar ngay khi khởi động để cử chỉ vuốt trái -> phải chính xác 100%.
 */
(function initVouyAndroidBridge() {
    // QUAN TRỌNG: Chỉ chạy duy nhất ở cửa sổ gốc (top), tuyệt đối không chạy trong iframe con hay about:blank
    if (window !== window.top) return;
    if (window.__VOUY_ANDROID_BRIDGE_READY__) return;
    const native = window.VouyNative;
    if (!native) return;

    window.__VOUY_ANDROID_BRIDGE_READY__ = true;
    document.documentElement.classList.add('is-android-app');

    // =========================================================================
    // 1. CSS TỐI ƯU RIÊNG CHO APP ANDROID (WEB & PWA KHÔNG BỊ ẢNH HƯỞNG)
    // =========================================================================
    const style = document.createElement('style');
    style.id = 'vouy-android-app-style';
    style.textContent = `
        html.is-android-app #btn-pwa-install,
        html.is-android-app #pwa-update-toast,
        html.is-android-app #pwa-offline-toast,
        html.is-android-app #ios-install-modal,
        html.is-android-app #android-app-invite-modal,
        html.is-android-app #lotus-mini-player,
        html.is-android-app #eco-topbar,
        html.is-android-app #assistive-btn,
        html.is-android-app #vouy-zen-visualizer {
            display: none !important;
        }
        html.is-android-app #content-frame,
        html.is-android-app #radio-frame,
        html.is-android-app #blog-frame,
        html.is-android-app #blog-frame.blog-frame-visible {
            background-color: #F9F7F2;
        }
        html.is-android-app #blog-frame.blog-frame-visible {
            width: 100%;
            flex: 1;
            min-height: 0;
            border: none;
            display: block;
        }
        html.is-android-app #blog-frame.hidden {
            display: none !important;
        }
        html.is-android-app.dark #content-frame,
        html.is-android-app[data-theme="dark"] #content-frame,
        html.is-android-app.dark #radio-frame,
        html.is-android-app[data-theme="dark"] #radio-frame,
        html.is-android-app.dark #blog-frame,
        html.is-android-app[data-theme="dark"] #blog-frame {
            background-color: #1E1919 !important;
        }
        html.is-android-app #radio-frame.radio-frame-bg,
        html.is-android-app #blog-frame.blog-frame-bg {
            position: absolute !important;
            top: 0 !important;
            left: 0 !important;
            right: 0 !important;
            bottom: 0 !important;
            width: 100% !important;
            height: 100% !important;
            visibility: hidden !important;
            opacity: 0 !important;
            pointer-events: none !important;
            border: none !important;
            z-index: -1 !important;
        }
        html.is-android-app #home-view.hidden {
            display: block !important;
            position: absolute !important;
            top: 0 !important;
            left: 0 !important;
            right: 0 !important;
            bottom: 0 !important;
            visibility: hidden !important;
            opacity: 0 !important;
            pointer-events: none !important;
            z-index: -2 !important;
        }
        html.is-android-app #home-theme-btn {
            top: calc(0.85rem + var(--android-safe-top, 0px));
        }
        html.is-android-app .home-scroll-area {
            padding-top: calc(0.85rem + var(--android-safe-top, 0px));
            padding-bottom: calc(1.25rem + var(--android-safe-bottom, 0px));
        }
        html.is-android-app .vouy-right-stack {
            display: flex !important;
            flex-direction: column !important;
            align-items: center !important;
            justify-content: center !important;
            gap: 5px !important;
            flex-shrink: 0 !important;
            min-width: 62px;
        }
        html.is-android-app .vouy-right-stack > span {
            width: 100%;
            text-align: center;
            font-size: 10.5px;
            line-height: 1.25;
            padding: 2px 6px;
        }
        html.is-android-app .vouy-right-stack > i.fa-chevron-right {
            display: none !important;
        }
        .vouy-actions-row {
            display: flex;
            align-items: center;
            justify-content: center;
            gap: 6px;
        }
        .vouy-dl-btn,
        .vouy-share-btn {
            width: 28px;
            height: 28px;
            border-radius: 9999px;
            border: 1px solid rgba(140, 74, 74, 0.25);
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
        .vouy-dl-btn:active,
        .vouy-share-btn:active { transform: scale(0.9); }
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
        html[data-theme="dark"] .vouy-dl-btn,
        html[data-theme="dark"] .vouy-share-btn {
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
    // 2. ĐỒNG BỘ SAFE AREA & CHẾ ĐỘ SÁNG/TỐI (1 NGUỒN CHÂN LÝ DUY NHẤT - FIX BUG 1)
    // =========================================================================
    window.__VOUY_SET_SAFE_AREA__ = function (topPx, bottomPx) {
        const root = document.documentElement;
        root.style.setProperty('--android-safe-top', `${Math.max(0, Number(topPx) || 0)}px`);
        root.style.setProperty('--android-safe-bottom', `${Math.max(0, Number(bottomPx) || 0)}px`);
    };

    function resolveConfirmedWebTheme() {
        // 1. Ưu tiên tuyệt đối giá trị từ vouy-theme.js đã khởi tạo
        if (window.VouyTheme && typeof window.VouyTheme.get === 'function') {
            return window.VouyTheme.get() === 'dark' ? 'dark' : 'light';
        }
        // 2. Nếu thuộc tính data-theme đã được gán rõ ràng
        const attr = document.documentElement.getAttribute('data-theme');
        if (attr === 'dark' || attr === 'light') return attr;
        // 3. Nếu người dùng đã lưu lựa chọn trong localStorage
        try {
            const saved = localStorage.getItem('theme');
            if (saved === 'dark' || saved === 'light') return saved;
        } catch (_e) {}
        return null; // Chưa xác định -> tuyệt đối KHÔNG tự đoán thành 'light'
    }

    let isApplyingNativeTheme = false;
    let notifiedThemeInCurrentTick = false;

    function notifyNativeTheme(mode) {
        if (mode !== 'dark' && mode !== 'light') return;
        if (isApplyingNativeTheme || window.__VOUY_APPLYING_NATIVE_THEME__) return;
        try {
            native.onThemeChanged?.(mode);
        } catch (_e) {}
    }

    function applyFallbackRootTheme(target) {
        const isDark = target === 'dark';
        const root = document.documentElement;
        if (!root) return;
        try {
            localStorage.setItem('theme', target);
        } catch (_e) {}
        root.classList.toggle('dark', isDark);
        root.classList.toggle('light', !isDark);
        root.setAttribute('data-theme', target);
        root.style.colorScheme = target;
        root.style.backgroundColor = isDark ? '#1E1919' : '';
    }

    window.__VOUY_APPLY_NATIVE_THEME__ = function (prefMode, resolvedMode) {
        const target = resolvedMode === 'dark' ? 'dark' : 'light';
        isApplyingNativeTheme = true;
        window.__VOUY_APPLYING_NATIVE_THEME__ = true;
        try {
            // Luôn lưu màu thực tế (dark/light) vào localStorage trong WebView Android
            // để chống lệch prefers-color-scheme khi bật FORCE_DARK_OFF; chế độ 'system' do SharedPreferences Native quản lý.
            try { localStorage.setItem('theme', target); } catch (_e) {}
            if (window.VouyTheme && typeof window.VouyTheme.apply === 'function') {
                window.VouyTheme.apply(target, { propagate: true, userInitiated: false });
                return true;
            }
            if (window.VouyTheme && typeof window.VouyTheme.set === 'function') {
                window.VouyTheme.set(target);
                return true;
            }
            applyFallbackRootTheme(target);
            return true;
        } catch (_e) {
            return false;
        } finally {
            isApplyingNativeTheme = false;
            window.__VOUY_APPLYING_NATIVE_THEME__ = false;
        }
    };

    // Đồng bộ ngay từ khung hình đầu tiên (DOCUMENT_START) với trạng thái Native chuẩn xác
    try {
        if (typeof native.getResolvedTheme === 'function') {
            const initResolved = native.getResolvedTheme() === 'dark' ? 'dark' : 'light';
            const initPref = (typeof native.getThemePreference === 'function') ? native.getThemePreference() : initResolved;
            window.__VOUY_APPLY_NATIVE_THEME__(initPref, initResolved);
        }
    } catch (_e) {}

    // CHỈ báo ngược lên Native khi người dùng THỰC SỰ chủ động bấm đổi Sáng/Tối (không bao giờ báo trên passive apply -> giữ bền vững chế độ Hệ thống)
    window.addEventListener('vouy:theme-change', (ev) => {
        if (isApplyingNativeTheme || window.__VOUY_APPLYING_NATIVE_THEME__) return;
        if (!ev || !ev.detail || ev.detail.userInitiated !== true) return;
        const m = ev.detail.theme || resolveConfirmedWebTheme();
        if (m) {
            notifiedThemeInCurrentTick = true;
            notifyNativeTheme(m);
            setTimeout(() => { notifiedThemeInCurrentTick = false; }, 0);
        }
    });

    // Tương thích cả bản vouy-theme.js cũ trên server (chưa gắn userInitiated): bắt cú bấm trực tiếp vào nút đổi Sáng/Tối
    document.addEventListener('click', (ev) => {
        if (isApplyingNativeTheme || window.__VOUY_APPLYING_NATIVE_THEME__) return;
        const btn = ev.target && ev.target.closest
            ? ev.target.closest('[data-vouy-theme-toggle], #home-theme-btn, button[onclick*="toggleVouyTheme"]')
            : null;
        if (!btn) return;
        if (notifiedThemeInCurrentTick) return;
        const m = resolveConfirmedWebTheme();
        if (m) notifyNativeTheme(m);
    });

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
                if (interceptAnchorDownload(a)) ev.preventDefault();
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
    // 4. ĐỊNH VỊ ĐA NGUỒN (GPS + MẠNG DI ĐỘNG/WI-FI + IP) CHO WIDGET THỜI TIẾT (v2.3)
    // =========================================================================
    let gpsBtnResetTimer = null;

    function resetGpsWeatherButton() {
        clearTimeout(gpsBtnResetTimer);
        const btn = document.getElementById('vouy-gps-loc-btn');
        if (btn) {
            btn.disabled = false;
            btn.innerHTML = '<i class="fa-solid fa-location-crosshairs"></i><span>Vị trí của tôi</span>';
        }
    }

    async function fallbackUpdateWeatherDom(lat, lon, cityName) {
        const locEl = document.getElementById('location-name');
        if (locEl) {
            locEl.innerHTML = '<i class="fa-solid fa-location-dot mr-1"></i><span></span>';
            const sp = locEl.querySelector('span');
            if (sp) sp.textContent = cityName;
        }
        try {
            const url = `https://api.open-meteo.com/v1/forecast?latitude=${encodeURIComponent(lat)}&longitude=${encodeURIComponent(lon)}&current=temperature_2m,weather_code&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max&timezone=auto`;
            const res = await fetch(url);
            if (!res.ok) return;
            const data = await res.json();
            const codes = {
                0: { desc: 'Trời quang', icon: 'fa-solid fa-sun' },
                1: { desc: 'Ít mây', icon: 'fa-solid fa-cloud-sun' },
                2: { desc: 'Nhiều mây', icon: 'fa-solid fa-cloud' },
                3: { desc: 'Trời u ám', icon: 'fa-solid fa-cloud' },
                45: { desc: 'Sương mù', icon: 'fa-solid fa-smog' },
                48: { desc: 'Sương mù lạnh', icon: 'fa-solid fa-smog' },
                51: { desc: 'Mưa phùn nhẹ', icon: 'fa-solid fa-cloud-rain' },
                53: { desc: 'Mưa phùn', icon: 'fa-solid fa-cloud-rain' },
                55: { desc: 'Mưa phùn dày', icon: 'fa-solid fa-cloud-showers-heavy' },
                61: { desc: 'Mưa nhỏ', icon: 'fa-solid fa-cloud-rain' },
                63: { desc: 'Mưa vừa', icon: 'fa-solid fa-cloud-rain' },
                65: { desc: 'Mưa to', icon: 'fa-solid fa-cloud-showers-heavy' },
                80: { desc: 'Mưa rào nhẹ', icon: 'fa-solid fa-cloud-sun-rain' },
                81: { desc: 'Mưa rào', icon: 'fa-solid fa-cloud-showers-heavy' },
                82: { desc: 'Mưa rào to', icon: 'fa-solid fa-cloud-showers-heavy' },
                95: { desc: 'Dông sét', icon: 'fa-solid fa-cloud-bolt' },
                96: { desc: 'Dông sét, mưa đá', icon: 'fa-solid fa-cloud-bolt' },
                99: { desc: 'Bão sấm sét dữ dội', icon: 'fa-solid fa-cloud-bolt' }
            };
            const curTempEl = document.getElementById('current-temp');
            const maxEl = document.getElementById('temp-max');
            const minEl = document.getElementById('temp-min');
            const rainEl = document.getElementById('rain-chance');
            const descEl = document.getElementById('weather-desc');
            const iconEl = document.getElementById('weather-icon');
            const thunderEl = document.getElementById('thunder-warning');

            if (curTempEl && data.current) curTempEl.textContent = `${Math.round(data.current.temperature_2m)}°`;
            if (maxEl && data.daily?.temperature_2m_max) maxEl.textContent = `${Math.round(data.daily.temperature_2m_max[0])}°`;
            if (minEl && data.daily?.temperature_2m_min) minEl.textContent = `${Math.round(data.daily.temperature_2m_min[0])}°`;
            if (rainEl && data.daily?.precipitation_probability_max) rainEl.textContent = `${data.daily.precipitation_probability_max[0]}%`;

            const curCode = data.current?.weather_code;
            const info = codes[curCode] || { desc: 'Có mây', icon: 'fa-solid fa-cloud' };
            if (descEl) descEl.textContent = info.desc;
            if (iconEl) iconEl.className = `text-4xl sm:text-5xl text-clay ${info.icon}`;
            if (thunderEl) {
                const isThunder = [95, 96, 99].includes(curCode) || [95, 96, 99].includes(data.daily?.weather_code?.[0]);
                thunderEl.textContent = isThunder ? 'Nguy cơ cao' : 'An toàn';
            }
        } catch (_e) {}
    }

    window.__VOUY_ON_NATIVE_LOCATION__ = async function (lat, lon, resolvedCityName, _sourceLabel) {
        try {
            resetGpsWeatherButton();
            const numLat = Number(lat);
            const numLon = Number(lon);
            if (!Number.isFinite(numLat) || !Number.isFinite(numLon)) return;

            let cityName = (resolvedCityName && String(resolvedCityName).trim()) ? String(resolvedCityName).trim() : '';
            if (!cityName || cityName === 'Vị trí hiện tại') {
                try {
                    const res = await fetch(`https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=${numLat}&longitude=${numLon}&localityLanguage=vi`);
                    if (res.ok) {
                        const d = await res.json();
                        cityName = d.city || d.locality || d.principalSubdivision || cityName;
                    }
                } catch (_e) {}
            }
            if (!cityName) cityName = 'Vị trí hiện tại';

            try {
                localStorage.setItem('weather_lat', String(numLat));
                localStorage.setItem('weather_lon', String(numLon));
                localStorage.setItem('weather_name', cityName);
            } catch (_e) {}

            if (typeof window.__VOUY_SET_WEATHER_LOCATION__ === 'function') {
                window.__VOUY_SET_WEATHER_LOCATION__(numLat, numLon, cityName);
            } else {
                await fallbackUpdateWeatherDom(numLat, numLon, cityName);
            }

            const modal = document.getElementById('weather-search-modal');
            if (modal) {
                modal.classList.add('hidden');
                modal.classList.remove('flex');
            }
        } catch (_e) {
            resetGpsWeatherButton();
        }
    };

    window.__VOUY_ON_NATIVE_LOCATION_ERROR__ = function () {
        resetGpsWeatherButton();
    };

    function injectGpsWeatherButton() {
        const modal = document.getElementById('weather-search-modal');
        if (!modal || typeof native.requestCurrentLocation !== 'function') return;

        let btn = document.getElementById('vouy-gps-loc-btn');
        if (!btn) {
            const quickContainer = modal.querySelector('.quick-city-btn')?.parentElement;
            if (!quickContainer) return;
            btn = document.createElement('button');
            btn.type = 'button';
            btn.id = 'vouy-gps-loc-btn';
            btn.className = 'text-[11px] px-2.5 py-1 rounded-full bg-clay text-white font-semibold shadow-sm active:scale-95 transition-all cursor-pointer flex items-center gap-1';
            btn.innerHTML = '<i class="fa-solid fa-location-crosshairs"></i><span>Vị trí của tôi</span>';
            quickContainer.prepend(btn);
        }

        if (btn.dataset.androidLocationBound === '1') return;
        btn.dataset.androidLocationBound = '1';
        btn.addEventListener('click', (e) => {
            e.preventDefault();
            e.stopPropagation();
            btn.disabled = true;
            btn.innerHTML = '<i class="fa-solid fa-spinner fa-spin"></i><span>Đang định vị...</span>';
            clearTimeout(gpsBtnResetTimer);
            gpsBtnResetTimer = setTimeout(resetGpsWeatherButton, 12000);
            try { native.requestCurrentLocation(); } catch (_e) { resetGpsWeatherButton(); }
        });
    }

    // =========================================================================
    // 5. TRẠNG THÁI ỨNG DỤNG CON SIDEBAR, ROUTE SYNC & CẦU NỐI POSTMESSAGE 2 CHIỀU
    // =========================================================================
    const STUDIO_PAGES = [
        'vouy-studio.html', 'bientapaudio.html', 'vo-uy-media-studio.html', 'vo-uy-visualizer.html',
        'pic2video.html', 'phudestudio.html', 'xoalogo.html',
        'pdf.html', 'nen-anh.html', 'doiten.html', 'thietkeweb.html'
    ];
    let currentRouteMode = 'home';

    function isSidebarToolUrl(pageUrl) {
        const clean = String(pageUrl || '').trim().toLowerCase();
        if (!clean || clean === 'home' || clean === 'about:blank' || clean.endsWith('/thoitiet.html') || clean === 'thoitiet.html') {
            return false;
        }
        if (STUDIO_PAGES.some((p) => clean.includes(p))) return true;
        try {
            const buttons = document.querySelectorAll('#sidebar .nav-btn[data-page]');
            for (const btn of buttons) {
                const dp = String(btn.dataset.page || '').trim().toLowerCase();
                if (!dp || dp === 'home' || dp === '#' || dp === 'thoitiet.html') continue;
                const normDp = dp.replace(/\/+$/, '');
                const normClean = clean.replace(/\/+$/, '');
                if (normClean === normDp || normClean.endsWith('/' + normDp) || (normDp.startsWith('http') && normClean.startsWith(normDp))) {
                    return true;
                }
            }
        } catch (_e) {}
        return false;
    }

    function notifyWorkspaceMode(pageUrl, explicitMode) {
        const mode = explicitMode || currentRouteMode;
        const hideMenu = mode === 'tool' || isSidebarToolUrl(pageUrl);
        try { native.onWorkspaceModeChanged?.(hideMenu, String(pageUrl || '')); } catch (_e) {}
    }

    window.addEventListener('vouy:route-change', (ev) => {
        const detail = ev?.detail || {};
        const mode = String(detail.mode || 'home');
        const url = String(detail.url || mode || 'home');
        currentRouteMode = mode;
        notifyWorkspaceMode(url, mode);
        try {
            native.onRouteChanged?.(String(detail.host || 'vouy.io.vn'), mode);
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
            return;
        }

        if (data.type === 'VOUY_THEME_FROM_CHILD' && (data.theme === 'dark' || data.theme === 'light')) {
            if (!notifiedThemeInCurrentTick) {
                notifiedThemeInCurrentTick = true;
                notifyNativeTheme(data.theme);
                setTimeout(() => { notifiedThemeInCurrentTick = false; }, 0);
            }
        }

        // Bug Auth Android (v2.2): Chặn YEU_CAU_DANG_NHAP_FIREBASE từ quanlyapi.html & VOUY_ANDROID_GOOGLE_LOGIN từ niemkinh
        if (data.type === 'YEU_CAU_DANG_NHAP_FIREBASE' && typeof native.signInWithGoogle === 'function') {
            ev.stopImmediatePropagation();
            try { native.signInWithGoogle('vouy'); } catch (_e) {}
            return;
        }

        if (data.type === 'VOUY_ANDROID_GOOGLE_LOGIN' && typeof native.signInWithGoogle === 'function') {
            const target = String(data.target || 'niemkinh');
            try { native.signInWithGoogle(target); } catch (_e) {}
            return;
        }

        if ((data.type === 'YEU_CAU_DANG_XUAT_FIREBASE' || data.type === 'VOUY_ANDROID_GOOGLE_LOGOUT') && typeof native.signOutGoogle === 'function') {
            try { native.signOutGoogle(); } catch (_e) {}
            if (data.type === 'VOUY_ANDROID_GOOGLE_LOGOUT') return;
        }

        if (data.type === 'VOUY_SHARE_REQUEST' && data.url) {
            try { native.shareContent?.(String(data.title || 'Vô Úy Blog'), String(data.text || ''), String(data.url)); } catch (_e) {}
            return;
        }

        if (data.type === 'VOUY_DOWNLOAD_TRACK' && data.track) {
            try { native.downloadAudioTrack?.(JSON.stringify(data.track)); } catch (_e) {}
            return;
        }

        // Bug 3: Nhận lệnh điều khiển 2 chiều từ Radio / Blog gửi thẳng xuống Jetpack Media3
        if (data.type === 'VOUY_NATIVE_AUDIO_CMD') {
            switch (data.cmd) {
                case 'toggle': native.toggleAudioPlayback?.(); break;
                case 'pause': native.pauseAudioPlayback?.(); break;
                case 'next': native.nextAudioTrack?.(); break;
                case 'prev': native.prevAudioTrack?.(); break;
                case 'stop': native.stopAudioPlayback?.(); break;
                case 'seek':
                    if (Number.isFinite(Number(data.seconds))) {
                        native.seekAudioToSeconds?.(Number(data.seconds));
                    }
                    break;
                case 'sleep':
                    native.setAudioSleepMinutes?.(Number(data.minutes) || 0);
                    break;
            }
            return;
        }

        // Bảo vệ tuyệt đối không phát chồng 2 tiếng nếu iframe Radio cũ tự phát HTML <audio>
        if (data.type === 'VOUY_RADIO_STATE' && data.isPlaying && nativeAudioState.isPlaying) {
            try { native.pauseAudioPlayback?.(); } catch (_e) {}
        }
    });

    // =========================================================================
    // 6. NÚT TẢI PHÁP THOẠI TRÊN TRANG CHỦ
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
        try {
            const cached = JSON.parse(localStorage.getItem('vouy_latest_radio_cache_v3') || localStorage.getItem('vouy_latest_radio_cache_v2') || '[]') || [];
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

            const shareBtn = document.createElement('button');
            shareBtn.type = 'button';
            shareBtn.className = 'vouy-share-btn';
            shareBtn.dataset.trackId = tid;
            shareBtn.title = 'Chia sẻ bài Pháp Thoại';
            shareBtn.innerHTML = '<i class="fa-solid fa-share-nodes"></i>';
            shareBtn.addEventListener('click', (e) => {
                e.preventDefault();
                e.stopPropagation();
                const shareUrl = meta.category
                    ? `https://radio.vouy.io.vn/?category=${encodeURIComponent(meta.category)}&track=${encodeURIComponent(tid)}`
                    : `https://radio.vouy.io.vn/?track=${encodeURIComponent(tid)}`;
                const shareTitle = `${meta.title} | Radio Vô Úy Blog`;
                const shareText = `Lắng nghe "${meta.title}" trên Radio Vô Úy Blog:`;
                try {
                    native.shareContent?.(shareTitle, shareText, shareUrl);
                } catch (_e) {}
            });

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

            const actionsRow = document.createElement('div');
            actionsRow.className = 'vouy-actions-row';
            actionsRow.appendChild(shareBtn);
            actionsRow.appendChild(dlBtn);

            const rightWrap = row.lastElementChild;
            if (rightWrap) {
                rightWrap.classList.add('vouy-right-stack');
                rightWrap.appendChild(actionsRow);
            } else {
                row.appendChild(actionsRow);
            }
        });

        refreshAllDownloadButtons();
    }

    // =========================================================================
    // 7. CẦU NỐI PHÁT RADIO NỀN 2 CHIỀU (1 TRÌNH PHÁT DUY NHẤT CHO HOME / RADIO / BLOG / THƯ VIỆN)
    // =========================================================================
    let nativeAudioState = {
        hasTrack: false,
        isPlaying: false,
        trackId: '',
        title: '',
        categoryName: 'Radio Vô Úy',
        currentTime: 0,
        duration: 0,
        isOffline: false
    };

    function broadcastAudioStateToFrames() {
        const frames = [
            document.getElementById('radio-frame'),
            document.getElementById('blog-frame'),
            document.getElementById('content-frame')
        ];
        frames.forEach((f) => {
            if (!f || !f.contentWindow) return;
            try {
                if (nativeAudioState.isPlaying) {
                    f.contentWindow.postMessage({ type: 'VOUY_RADIO_CMD', cmd: 'stop' }, '*');
                }
                f.contentWindow.postMessage({ type: 'VOUY_NATIVE_AUDIO_STATE', state: nativeAudioState }, '*');
                // Tương thích cả Blog widget nghe VOUY_HOST_PONG
                f.contentWindow.postMessage({ type: 'VOUY_HOST_PONG', isAndroidNative: true, state: nativeAudioState }, '*');
            } catch (_e) {}
        });
    }

    window.__VOUY_ON_NATIVE_AUDIO_STATE__ = function (jsonState) {
        try {
            const st = typeof jsonState === 'string' ? JSON.parse(jsonState) : jsonState;
            if (!st || typeof st !== 'object') return;
            nativeAudioState = Object.assign(nativeAudioState, st);
            window.dispatchEvent(new CustomEvent('vouy:radio-playback-change', { detail: nativeAudioState }));
            broadcastAudioStateToFrames();
        } catch (_e) {}
    };

    function hookLotusPlayerToNative() {
        const player = window.VouyLotusPlayer;
        if (!player || player.__VOUY_NATIVE_HOOKED__ || typeof native.playAudioTrack !== 'function') return;
        player.__VOUY_NATIVE_HOOKED__ = true;

        const origToggleLocal = player.toggleLocalTrack;
        const origPlayLocal = player.playLocalTrack;

        player.playLocalTrack = function (track, playlist, opts) {
            if (track && (track.audioUrl || track.url)) {
                try {
                    const queueMode = (opts && opts.mode) || (track && track.queueMode) || '';
                    const normalized = Object.assign({}, track, {
                        audioUrl: track.audioUrl || track.url,
                        queueMode: queueMode
                    });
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
            return origPlayLocal ? origPlayLocal(track, playlist, opts) : false;
        };

        player.toggleLocalTrack = function (track, playlist, opts) {
            if (track && track.id && nativeAudioState.hasTrack && nativeAudioState.trackId === track.id) {
                try {
                    native.toggleAudioPlayback?.();
                    return true;
                } catch (_e) {}
            }
            if (track && (track.audioUrl || track.url)) {
                return player.playLocalTrack(track, playlist, opts);
            }
            return origToggleLocal ? origToggleLocal(track, playlist, opts) : false;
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
    // 8. ĐIỀU HƯỚNG TỪ NATIVE BOTTOM BAR, VUỐT MỞ SIDEBAR & NÚT BACK
    // =========================================================================
    window.__VOUY_NAVIGATE_FROM_NATIVE__ = function (action, url, title) {
        try {
            if (action === 'home') {
                currentRouteMode = 'home';
                notifyWorkspaceMode('home', 'home');
                if (typeof showHomeView === 'function') showHomeView();
                return true;
            }
            if (action === 'home_top') {
                currentRouteMode = 'home';
                notifyWorkspaceMode('home', 'home');
                if (typeof showHomeView === 'function') showHomeView();
                const scroller = document.querySelector('.home-scroll-area');
                if (scroller) scroller.scrollTo({ top: 0, behavior: 'smooth' });
                return true;
            }
            if (action === 'eco' && url) {
                currentRouteMode = 'eco';
                notifyWorkspaceMode(url, 'eco');
                if (typeof openEcosystemApp === 'function') {
                    openEcosystemApp(null, url, title || 'Vô Úy', 'fa-spa', '');
                    return true;
                }
            }
            if (action === 'eco_reload' && url) {
                currentRouteMode = 'eco';
                notifyWorkspaceMode(url, 'eco');
                const isRadio = url.includes('radio.vouy.io.vn');
                const isBlog = url.includes('blog.vouy.io.vn');
                const frame = isRadio
                    ? document.getElementById('radio-frame')
                    : (isBlog && document.getElementById('blog-frame'))
                        ? document.getElementById('blog-frame')
                        : document.getElementById('content-frame');
                if (frame) {
                    frame.dataset.loadedHost = '';
                    if (!isRadio && !isBlog) frame.dataset.frameMode = '';
                }
                if (typeof window.openEcosystemApp === 'function') {
                    window.openEcosystemApp(null, url, title || 'Vô Úy', 'fa-spa', '', true);
                    return true;
                }
                if (frame) {
                    frame.src = url;
                }
                return true;
            }
            if (action === 'tool' && url) {
                currentRouteMode = 'tool';
                notifyWorkspaceMode(url, 'tool');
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
                    if (!notifiedThemeInCurrentTick) {
                        const m = resolveConfirmedWebTheme();
                        if (m) notifyNativeTheme(m);
                    }
                    return true;
                }
            }
        } catch (err) {
            console.error('[VouyAndroidBridge] Navigation error:', err);
        }
        return false;
    };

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

    window.__VOUY_CLOSE_SIDEBAR_IF_OPEN__ = function () {
        try {
            const sidebar = document.getElementById('sidebar');
            if (!sidebar) return false;
            if (!sidebar.classList.contains('-translate-x-full') && typeof closeSidebar === 'function') {
                closeSidebar();
                return true;
            }
        } catch (_e) {}
        return false;
    };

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
            } else if (sx <= 60 && !document.body.classList.contains('is-guest')) {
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
            if (tracking && dx > 64 && dx > dy * 1.8) {
                window.__VOUY_OPEN_SIDEBAR_IF_LOGGED_IN__();
            } else if (closing && dx < -55 && Math.abs(dx) > dy * 1.5) {
                if (typeof closeSidebar === 'function') closeSidebar();
            }
            tracking = false;
            closing = false;
        }, { passive: true });
    })();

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

    function syncAuthStateToNative() {
        try {
            const loggedIn = document.body ? !document.body.classList.contains('is-guest') : false;
            const role = localStorage.getItem('savedRole') || '';
            native.onAuthStateChanged?.(loggedIn, localStorage.getItem('savedEmail') || '', role);
            if (typeof native.syncAdminReleaseToken === 'function') {
                const adminTok = (loggedIn && role === 'super_admin') ? (localStorage.getItem('admin_token') || '') : '';
                native.syncAdminReleaseToken(adminTok);
            }
        } catch (_e) {}
    }

    window.__VOUY_HANDLE_ANDROID_BACK__ = function () {
        try {
            const modalIds = ['login-modal', 'register-modal', 'weather-search-modal', 'password-modal', 'admin-password-modal'];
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

            const homeView = document.getElementById('home-view');
            if (homeView && homeView.classList.contains('hidden')) {
                currentRouteMode = 'home';
                notifyWorkspaceMode('home', 'home');
                if (typeof showHomeView === 'function') {
                    showHomeView();
                    return true;
                }
            }
        } catch (_e) {}
        return false;
    };

    // =========================================================================
    // 8B. NHẬN GOOGLE CREDENTIAL TỪ ANDROID NATIVE -> ĐĂNG NHẬP FIREBASE TRONG WEBVIEW (v2.2)
    // =========================================================================
    function patchFirebaseLoginHook() {
        if (typeof native.signInWithGoogle !== 'function') return;
        window.loginFirebaseTuIframe = function () {
            try { native.signInWithGoogle('vouy'); } catch (_e) {}
        };
        const btnAuth = document.getElementById('btn-firebase-auth');
        if (btnAuth && btnAuth.onclick && String(btnAuth.onclick).includes('/auth.html')) {
            btnAuth.onclick = window.loginFirebaseTuIframe;
        }
    }

    window.__VOUY_ON_NATIVE_GOOGLE_CREDENTIAL__ = async function (target, idToken, accessToken, errorMsg) {
        const cleanTarget = String(target || 'vouy');
        const cleanId = String(idToken || '');
        const cleanAccess = String(accessToken || '');
        const cleanErr = String(errorMsg || '');

        if (cleanTarget === 'vouy') {
            if (cleanErr) {
                if (cleanErr !== 'cancelled') {
                    console.error('[VouyAndroidBridge] Native Google Sign-In error:', cleanErr);
                }
                return;
            }
            if (!cleanId && !cleanAccess) return;
            try {
                if (typeof firebase !== 'undefined' && firebase.auth && firebase.auth.GoogleAuthProvider) {
                    const cred = firebase.auth.GoogleAuthProvider.credential(cleanId || null, cleanAccess || null);
                    await firebase.auth().signInWithCredential(cred);
                }
                // Đồng bộ ngay lập tức sang iframe quanlyapi.html (cùng origin vouy.io.vn) không cần reload
                const contentFrame = document.getElementById('content-frame');
                if (contentFrame && contentFrame.contentWindow) {
                    try {
                        const childWin = contentFrame.contentWindow;
                        if (childWin.location.origin === window.location.origin && childWin.firebase && childWin.firebase.auth) {
                            const childCred = childWin.firebase.auth.GoogleAuthProvider.credential(cleanId || null, cleanAccess || null);
                            await childWin.firebase.auth().signInWithCredential(childCred);
                        }
                    } catch (_e) {}
                }
            } catch (err) {
                console.error('[VouyAndroidBridge] Firebase signInWithCredential (vouy) failed:', err);
                alert('Không thể hoàn tất đăng nhập Firebase: ' + (err && err.message ? err.message : 'Lỗi không xác định'));
            }
            return;
        }

        // Chuyển tiếp Google Credential vào iframe ứng dụng con (chỉ allowlist origin chính chủ, không dùng '*')
        const TRUSTED_AUTH_ORIGINS = {
            niemkinh: 'https://niemkinh.vouy.io.vn'
        };
        const targetOrigin = TRUSTED_AUTH_ORIGINS[cleanTarget];
        const contentFrame = document.getElementById('content-frame');
        if (targetOrigin && contentFrame && contentFrame.contentWindow) {
            try {
                contentFrame.contentWindow.postMessage({
                    type: 'VOUY_ANDROID_GOOGLE_CREDENTIAL',
                    target: cleanTarget,
                    idToken: cleanId,
                    accessToken: cleanAccess,
                    error: cleanErr
                }, targetOrigin);
            } catch (_e) {}
        }
    };

    // =========================================================================
    // 8C. TỰ CHỮA LÀNH IFRAME BLOG CỐ ĐỊNH & VỊ TRÍ CUỘN TRANG CHỦ (TƯƠNG THÍCH CẢ SERVER CŨ)
    // =========================================================================
    function ensurePersistentBlogAndHomeScroll() {
        const existingBlogFrame = document.getElementById('blog-frame');
        if (existingBlogFrame) {
            if (existingBlogFrame.dataset.androidAudioBound !== '1') {
                existingBlogFrame.dataset.androidAudioBound = '1';
                existingBlogFrame.addEventListener('load', () => {
                    broadcastAudioStateToFrames();
                });
            }
            return;
        }

        const wrapper = document.getElementById('main-content-wrapper');
        if (!wrapper) return;

        const blogFrame = document.createElement('iframe');
        blogFrame.id = 'blog-frame';
        blogFrame.src = 'about:blank';
        blogFrame.className = 'hidden';
        blogFrame.title = 'Vô Úy Blog';
        blogFrame.setAttribute('allow', 'web-share *; clipboard-read *; clipboard-write *; autoplay *; fullscreen *; encrypted-media *; picture-in-picture *');
        blogFrame.dataset.androidAudioBound = '1';

        const radioFrame = document.getElementById('radio-frame');
        if (radioFrame && radioFrame.parentNode === wrapper) {
            wrapper.insertBefore(blogFrame, radioFrame.nextSibling);
        } else {
            wrapper.appendChild(blogFrame);
        }

        const homeView = document.getElementById('home-view');
        const contentFrame = document.getElementById('content-frame');
        const ecoOpenExternal = document.getElementById('eco-open-external');
        const homeScrollArea = document.querySelector('.home-scroll-area');

        let polySavedHomeScrollTop = 0;
        let polyBlogForeground = false;
        let polyBlogLoaded = false;
        let polyBlogUrl = '';

        if (homeScrollArea) {
            homeScrollArea.addEventListener('scroll', () => {
                if (homeView && !homeView.classList.contains('hidden')) {
                    polySavedHomeScrollTop = homeScrollArea.scrollTop;
                }
            }, { passive: true });
        }

        function polyRememberHomeScroll() {
            if (homeScrollArea && homeView && !homeView.classList.contains('hidden')) {
                polySavedHomeScrollTop = homeScrollArea.scrollTop;
            }
        }

        function polyRestoreHomeScroll() {
            if (!homeScrollArea) return;
            const targetTop = polySavedHomeScrollTop;
            if (Math.abs(homeScrollArea.scrollTop - targetTop) > 1) {
                homeScrollArea.scrollTop = targetTop;
            }
            requestAnimationFrame(() => {
                if (homeView && !homeView.classList.contains('hidden') && Math.abs(homeScrollArea.scrollTop - targetTop) > 1) {
                    homeScrollArea.scrollTop = targetTop;
                }
            });
        }

        function polyIsBlogUrl(url) {
            try {
                return new URL(url, window.location.href).hostname.toLowerCase() === 'blog.vouy.io.vn';
            } catch (_e) {
                return String(url || '').toLowerCase().includes('blog.vouy.io.vn');
            }
        }

        function polyMoveBlogToBackground() {
            polyBlogForeground = false;
            if (polyBlogLoaded) {
                blogFrame.classList.remove('blog-frame-visible', 'hidden');
                blogFrame.classList.add('blog-frame-bg');
            } else {
                blogFrame.classList.remove('blog-frame-visible', 'blog-frame-bg');
                blogFrame.classList.add('hidden');
            }
        }

        blogFrame.addEventListener('load', () => {
            if (polyBlogForeground && typeof window.setEcoLoading === 'function') {
                window.setEcoLoading(false);
            }
            if (window.VouyTheme && typeof window.VouyTheme.syncIframes === 'function') {
                window.VouyTheme.syncIframes();
            }
            broadcastAudioStateToFrames();
        });

        const origShowHome = window.showHomeView;
        if (typeof origShowHome === 'function') {
            window.showHomeView = function () {
                polyMoveBlogToBackground();
                const res = origShowHome.apply(this, arguments);
                polyRestoreHomeScroll();
                return res;
            };
        }

        const origOpenTool = window.openToolPage;
        if (typeof origOpenTool === 'function') {
            window.openToolPage = function () {
                polyRememberHomeScroll();
                polyMoveBlogToBackground();
                return origOpenTool.apply(this, arguments);
            };
        }

        const origReloadEco = window.reloadEcosystemFrame;
        if (typeof origReloadEco === 'function') {
            window.reloadEcosystemFrame = function () {
                if (polyBlogForeground) {
                    if (typeof window.setEcoLoading === 'function') window.setEcoLoading(true);
                    blogFrame.src = polyBlogUrl || 'https://blog.vouy.io.vn/';
                    return;
                }
                return origReloadEco.apply(this, arguments);
            };
        }

        const origOpenEco = window.openEcosystemApp;
        if (typeof origOpenEco === 'function') {
            window.openEcosystemApp = function (event, url, title, iconClass, gaEvent, forceReload) {
                if (event && (event.ctrlKey || event.metaKey || event.shiftKey || event.button === 1)) {
                    return true;
                }
                if (!polyIsBlogUrl(url)) {
                    polyRememberHomeScroll();
                    polyMoveBlogToBackground();
                    return origOpenEco.apply(this, arguments);
                }

                if (event) event.preventDefault();
                if (!url) return false;
                if (gaEvent && typeof window.gtag === 'function') {
                    window.gtag('event', gaEvent);
                }

                const wasHomeVisible = Boolean(homeView && !homeView.classList.contains('hidden'));
                const wasBlogForeground = polyBlogForeground;
                polyRememberHomeScroll();
                if (homeView) homeView.classList.add('hidden');
                if (typeof window.setEcoTopbarVisible === 'function') window.setEcoTopbarVisible(true);
                if (ecoOpenExternal) ecoOpenExternal.href = url;
                if (typeof window.updateEcoActivePill === 'function') window.updateEcoActivePill(url);
                document.querySelectorAll('.nav-btn').forEach((b) => b.classList.remove('active'));

                if (typeof window.moveRadioFrameToBackground === 'function') {
                    window.moveRadioFrameToBackground();
                } else if (radioFrame) {
                    radioFrame.classList.remove('radio-frame-visible', 'hidden');
                    radioFrame.classList.add('radio-frame-bg');
                }
                if (contentFrame) {
                    contentFrame.classList.add('hidden');
                    if (contentFrame.dataset.frameMode === 'tool') {
                        contentFrame.dataset.frameMode = '';
                        contentFrame.dataset.loadedHost = '';
                        contentFrame.src = 'about:blank';
                    }
                }

                polyBlogForeground = true;
                blogFrame.title = title || 'Vô Úy Blog';
                blogFrame.classList.remove('hidden', 'blog-frame-bg');
                blogFrame.classList.add('blog-frame-visible');

                let parsedBlogUrl = null;
                try { parsedBlogUrl = new URL(url, window.location.href); } catch (_e) {}
                const hasSpecificBlogArticle = Boolean(
                    parsedBlogUrl &&
                    ((parsedBlogUrl.pathname && parsedBlogUrl.pathname !== '/') || parsedBlogUrl.search)
                );

                if (forceReload || !polyBlogLoaded) {
                    if (typeof window.setEcoLoading === 'function') window.setEcoLoading(true);
                    polyBlogLoaded = true;
                    polyBlogUrl = url;
                    blogFrame.src = url;
                } else if (hasSpecificBlogArticle && polyBlogUrl !== url) {
                    if (typeof window.setEcoLoading === 'function') window.setEcoLoading(true);
                    polyBlogUrl = url;
                    blogFrame.src = url;
                } else if (wasBlogForeground && !hasSpecificBlogArticle) {
                    if (typeof window.setEcoLoading === 'function') window.setEcoLoading(true);
                    polyBlogUrl = 'https://blog.vouy.io.vn/';
                    blogFrame.src = 'https://blog.vouy.io.vn/';
                } else {
                    if (typeof window.setEcoLoading === 'function') window.setEcoLoading(false);
                    if (ecoOpenExternal && polyBlogUrl) ecoOpenExternal.href = polyBlogUrl;
                }

                try {
                    if (wasHomeVisible) {
                        history.pushState({ vouyEco: true, url }, '', window.location.pathname + window.location.search);
                    } else {
                        history.replaceState({ vouyEco: true, url }, '', window.location.pathname + window.location.search);
                    }
                } catch (_e) {}

                if (window.VouyTheme && typeof window.VouyTheme.syncIframes === 'function') {
                    window.VouyTheme.syncIframes();
                }
                if (window.VouyLotusPlayer && typeof window.VouyLotusPlayer.syncVisibility === 'function') {
                    window.VouyLotusPlayer.syncVisibility();
                }
                window.dispatchEvent(new CustomEvent('vouy:route-change', {
                    detail: { host: 'blog.vouy.io.vn', mode: 'eco', url }
                }));
                return false;
            };
        }

        window.addEventListener('popstate', () => {
            if (polyBlogForeground && typeof window.showHomeView === 'function') {
                window.showHomeView(true);
            }
        });
    }

    // =========================================================================
    // 9. KHỞI ĐỘNG AN TOÀN SAU KHI DOM & VOUY-THEME ĐÃ SẴN SÀNG
    // =========================================================================
    function onReady() {
        ensurePersistentBlogAndHomeScroll();
        patchFirebaseLoginHook();
        hookLotusPlayerToNative();
        enhanceLatestRadioList();
        injectGpsWeatherButton();
        syncLpdshvCalendarToNative();
        syncAuthStateToNative();

        // Giao quyền đồng bộ theme khởi động cho Android Native (hỗ trợ đầy đủ Theo hệ thống / Sáng / Tối)
        try { native.onBridgeReady?.(); } catch (_e) {}
        try { native.requestDownloadStates?.(); } catch (_e) {}

        const listEl = document.getElementById('latest-radio-list');
        if (listEl && typeof MutationObserver !== 'undefined') {
            new MutationObserver(() => enhanceLatestRadioList()).observe(listEl, { childList: true });
        }

        const contentFrame = document.getElementById('content-frame');
        if (contentFrame) {
            contentFrame.addEventListener('load', () => {
                try {
                    const src = contentFrame.src || '';
                    const isVisible = !contentFrame.classList.contains('hidden');
                    if (isVisible && src && src !== 'about:blank' && (currentRouteMode === 'tool' || contentFrame.dataset.frameMode === 'tool' || isSidebarToolUrl(src))) {
                        notifyWorkspaceMode(src, 'tool');
                    }
                    if (contentFrame.contentWindow && contentFrame.contentWindow.location.origin === window.location.origin) {
                        patchWindowBlobDownloads(contentFrame.contentWindow);
                    }
                    broadcastAudioStateToFrames();
                } catch (_e) {}
            });
        }

        const radioFrame = document.getElementById('radio-frame');
        if (radioFrame) {
            radioFrame.addEventListener('load', () => {
                broadcastAudioStateToFrames();
            });
        }

        const sidebarEl = document.getElementById('sidebar');
        if (sidebarEl && typeof MutationObserver !== 'undefined') {
            let lastSidebarOpen = !sidebarEl.classList.contains('-translate-x-full');
            new MutationObserver(() => {
                const isOpen = !sidebarEl.classList.contains('-translate-x-full');
                if (isOpen !== lastSidebarOpen) {
                    lastSidebarOpen = isOpen;
                    try { native.onSidebarStateChanged?.(isOpen); } catch (_e) {}
                }
            }).observe(sidebarEl, { attributes: true, attributeFilter: ['class'] });
        }

        if (typeof MutationObserver !== 'undefined') {
            new MutationObserver(() => syncAuthStateToNative())
                .observe(document.body, { attributes: true, attributeFilter: ['class'] });
        }

        setTimeout(() => {
            enhanceLatestRadioList();
            syncLpdshvCalendarToNative();
            syncAuthStateToNative();
        }, 3000);
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', onReady, { once: true });
    } else {
        onReady();
    }
})();
