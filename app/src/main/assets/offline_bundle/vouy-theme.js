/**
 * vouy-theme.js — Quản lý Chế độ Sáng / Tối đồng bộ toàn hệ thống Vô Úy
 * Đồng bộ bảng màu Zen Dark (#1E1919 / #2A2424 / #E8DCC4 / #8C4A4A) từ Radio Vô Úy.
 * Chạy đồng bộ ngay trong <head> để KHÔNG chớp màn hình trắng (0 FOUC),
 * tự động đồng bộ tức thì qua iframe (kể cả iframe lồng trong Vô Úy Studio) & mọi tab.
 */
(function initVouyTheme() {
    if (window.__VOUY_THEME_LOADED__) return;
    window.__VOUY_THEME_LOADED__ = true;

    const THEME_CSS_VERSION = '20261208a';
    const THEME_CSS_HREF = '/vouy-theme.css?v=' + THEME_CSS_VERSION;
    const STORAGE_KEY = 'theme'; // Đồng nhất hoàn toàn với Radio Vô Úy (localStorage.theme)

    function getStoredTheme() {
        try {
            if (window.VouyNative && typeof window.VouyNative.getResolvedTheme === 'function') {
                const nativeMode = window.VouyNative.getResolvedTheme();
                if (nativeMode === 'dark' || nativeMode === 'light') return nativeMode;
            }
        } catch (_e) {}
        try {
            const saved = localStorage.getItem(STORAGE_KEY);
            if (saved === 'dark' || saved === 'light') return saved;
        } catch (_e) {}
        try {
            if (window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches) {
                return 'dark';
            }
        } catch (_e) {}
        return 'light';
    }

    function ensureStylesheet() {
        if (!document.head) return;
        if (document.getElementById('vouy-theme-css')) return;
        const existing = document.querySelector('link[href*="/vouy-theme.css"], link[href^="vouy-theme.css"]');
        if (existing) {
            existing.id = 'vouy-theme-css';
            return;
        }
        const link = document.createElement('link');
        link.id = 'vouy-theme-css';
        link.rel = 'stylesheet';
        link.href = THEME_CSS_HREF;
        document.head.appendChild(link);
    }

    function updateMetaThemeColor(mode) {
        const meta = document.querySelector('meta[name="theme-color"]');
        if (meta) {
            meta.setAttribute('content', mode === 'dark' ? '#1E1919' : '#8C4A4A');
        }
    }

    function updateButtons(mode) {
        const isDark = mode === 'dark';
        document.querySelectorAll('[data-vouy-theme-toggle]').forEach((btn) => {
            btn.setAttribute('aria-pressed', isDark ? 'true' : 'false');
            btn.setAttribute('title', isDark ? 'Chuyển sang Chế độ Sáng' : 'Chuyển sang Chế độ Tối');
            const icon = btn.querySelector('[data-vouy-theme-icon]');
            if (icon) {
                icon.classList.remove('fa-moon', 'fa-sun');
                icon.classList.add(isDark ? 'fa-sun' : 'fa-moon');
            }
            const label = btn.querySelector('[data-vouy-theme-label]');
            if (label) {
                label.textContent = isDark ? 'Giao diện Sáng' : 'Giao diện Tối';
            }
        });
    }

    let iframeResyncTimer = null;

    function postThemeToFrames(targetMode) {
        const frames = document.querySelectorAll('iframe');
        frames.forEach((frame) => {
            try {
                if (frame.contentWindow) {
                    frame.contentWindow.postMessage({ type: 'VOUY_THEME_CHANGE', theme: targetMode }, '*');
                }
            } catch (_e) {}
        });
    }

    function syncIframes(mode) {
        const targetMode = mode || getCurrentTheme();
        postThemeToFrames(targetMode);
        clearTimeout(iframeResyncTimer);
        iframeResyncTimer = setTimeout(() => {
            postThemeToFrames(getCurrentTheme());
        }, 140);
    }

    function getCurrentTheme() {
        return document.documentElement.getAttribute('data-theme') === 'dark' ? 'dark' : 'light';
    }

    function applyTheme(mode, options) {
        const opts = options || {};
        const isDark = mode === 'dark';
        const root = document.documentElement;

        if (isDark) {
            root.classList.add('dark');
            root.classList.remove('light');
            root.setAttribute('data-theme', 'dark');
            root.style.colorScheme = 'dark';
            root.style.backgroundColor = '#1E1919';
        } else {
            root.classList.remove('dark');
            root.classList.add('light');
            root.setAttribute('data-theme', 'light');
            root.style.colorScheme = 'light';
            root.style.backgroundColor = '';
        }

        if (document.head) {
            ensureStylesheet();
        }
        if (document.readyState !== 'loading') {
            updateButtons(isDark ? 'dark' : 'light');
        }
        updateMetaThemeColor(isDark ? 'dark' : 'light');

        if (opts.propagate !== false) {
            syncIframes(isDark ? 'dark' : 'light');
        }

        try {
            window.dispatchEvent(new CustomEvent('vouy:theme-change', { detail: { theme: isDark ? 'dark' : 'light' } }));
        } catch (_e) {}
    }

    function setTheme(mode) {
        const normalized = mode === 'dark' ? 'dark' : 'light';
        try {
            localStorage.setItem(STORAGE_KEY, normalized);
        } catch (_e) {}
        applyTheme(normalized, { propagate: true });
        return normalized;
    }

    function toggleTheme() {
        return setTheme(getCurrentTheme() === 'dark' ? 'light' : 'dark');
    }

    // Áp dụng NGAY LẬP TỨC trước khi trình duyệt vẽ trang (0 FOUC)
    const initialTheme = getStoredTheme();
    applyTheme(initialTheme, { propagate: false });

    // Cập nhật icon nút bấm & đồng bộ iframe sau khi DOM sẵn sàng
    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', () => {
            ensureStylesheet();
            const current = getCurrentTheme();
            updateMetaThemeColor(current);
            updateButtons(current);
            syncIframes(current);
        }, { once: true });
    }

    // Đồng bộ giữa các tab/cửa sổ cùng nguồn (vouy.io.vn)
    window.addEventListener('storage', (e) => {
        if (e.key === STORAGE_KEY && (e.newValue === 'dark' || e.newValue === 'light')) {
            applyTheme(e.newValue, { propagate: true });
        }
    });

    // Nhận lệnh đổi giao diện tức thì (2 chiều: cha <-> iframe con & các ứng dụng hệ sinh thái *.vouy.io.vn)
    function isTrustedVouyOrigin(origin) {
        if (!origin) return false;
        if (origin === window.location.origin) return true;
        try {
            const host = new URL(origin).hostname.toLowerCase();
            return host === 'vouy.io.vn' || host.endsWith('.vouy.io.vn') || host === 'localhost' || host === '127.0.0.1';
        } catch (_e) {
            return false;
        }
    }

    window.addEventListener('message', (e) => {
        const data = e && e.data;
        if (!data || typeof data !== 'object') return;

        if (data.type === 'VOUY_THEME_CHANGE' && (data.theme === 'dark' || data.theme === 'light')) {
            if (data.saveLocal !== false) {
                try { localStorage.setItem(STORAGE_KEY, data.theme); } catch (_e) {}
            }
            applyTheme(data.theme, { propagate: true });
        } else if (data.type === 'VOUY_THEME_REQUEST') {
            try {
                if (e.source && typeof e.source.postMessage === 'function') {
                    e.source.postMessage({ type: 'VOUY_THEME_CHANGE', theme: getCurrentTheme() }, '*');
                }
            } catch (_e) {}
        } else if (data.type === 'VOUY_THEME_FROM_CHILD' && (data.theme === 'dark' || data.theme === 'light') && isTrustedVouyOrigin(e.origin)) {
            try { localStorage.setItem(STORAGE_KEY, data.theme); } catch (_e) {}
            applyTheme(data.theme, { propagate: false });
            // Đồng bộ sang các iframe khác ngoài iframe vừa gửi
            document.querySelectorAll('iframe').forEach((frame) => {
                try {
                    if (frame.contentWindow && frame.contentWindow !== e.source) {
                        frame.contentWindow.postMessage({ type: 'VOUY_THEME_CHANGE', theme: data.theme }, '*');
                    }
                } catch (_e) {}
            });
        }
    });

    // Tự động theo hệ điều hành nếu người dùng chưa tự chọn thủ công
    try {
        if (window.matchMedia) {
            const mq = window.matchMedia('(prefers-color-scheme: dark)');
            const onOsChange = (ev) => {
                let hasManual = false;
                try { hasManual = !!localStorage.getItem(STORAGE_KEY); } catch (_e) {}
                if (!hasManual) {
                    applyTheme(ev.matches ? 'dark' : 'light', { propagate: true });
                }
            };
            if (typeof mq.addEventListener === 'function') mq.addEventListener('change', onOsChange);
            else if (typeof mq.addListener === 'function') mq.addListener(onOsChange);
        }
    } catch (_e) {}

    window.VouyTheme = {
        get: getCurrentTheme,
        set: setTheme,
        toggle: toggleTheme,
        apply: applyTheme,
        syncIframes: syncIframes,
        updateUI: () => updateButtons(getCurrentTheme())
    };
    window.toggleVouyTheme = toggleTheme;
})();
