(function () {
    'use strict';

    if (window.__DOUYIN_TV_INJECTED__) {
        return;
    }
    window.__DOUYIN_TV_INJECTED__ = true;

    var SPEEDS = [0.75, 1.0, 1.25, 1.5, 2.0];
    var QUALITIES = ['720P', '1080P', '智能'];
    var SEEK_STEP_SECONDS = 10;

    var state = {
        isMenuOpen: false,
        isLoginPage: false,
        isSubPage: false,
        isCaptchaVisible: false,
        danmakuEnabled: true,
        speedIndex: 1,
        qualityIndex: 0,
        skipPhotoMode: true,
        menuFocusZone: 'actions',
        menuFocusIdx: 0,
        subPageFocusZone: 'tabs',
        subPageTabIdx: 0,
        subPageGridIdx: 0,
        lastSkipTime: 0,
        consecutiveSkips: 0,
        wasLoggedIn: false,
        lastPathname: '',
        osdTimer: null,
        commentSyncTimer: null
    };

    var nativePort = null;

    function connectNativeBridge() {
        try {
            if (typeof browser !== 'undefined' && browser.runtime && browser.runtime.connectNative) {
                nativePort = browser.runtime.connectNative('DouyinTVBridge');
                nativePort.onMessage.addListener(function (msg) {
                    if (!msg) return;
                    if (msg.type === 'KEY' && msg.key) {
                        onKey(msg.key);
                    } else if (msg.type === 'PURGE_MEMORY') {
                        purgeMemory(!!msg.aggressive);
                    }
                });
                nativePort.onDisconnect.addListener(function () {
                    nativePort = null;
                    setTimeout(connectNativeBridge, 1500);
                });
                bridge.syncState();
            }
        } catch (e) {}
    }

    function postNative(payload) {
        try {
            if (!nativePort) connectNativeBridge();
            if (nativePort) nativePort.postMessage(payload);
        } catch (e) {}
    }

    var bridge = {
        syncState: function () {
            postNative({
                type: 'SYNC_STATE',
                isMenuOpen: state.isMenuOpen,
                isLoginPage: state.isLoginPage,
                isSubPage: state.isSubPage,
                isCaptchaVisible: state.isCaptchaVisible,
                hasActiveVideo: !!getActiveVideo()
            });
        },
        toast: function (msg) {
            postNative({ type: 'TOAST', msg: String(msg || '') });
        },
        onLoginSuccess: function () {
            postNative({ type: 'LOGIN_SUCCESS' });
        },
        onLoginInvalid: function () {
            postNative({ type: 'LOGIN_INVALID' });
        },
        onCaptchaState: function (visible, ratioX, ratioY, isSlider) {
            postNative({
                type: 'CAPTCHA_STATE',
                visible: !!visible,
                ratioX: Number(ratioX) || 0.42,
                ratioY: Number(ratioY) || 0.62,
                isSlider: !!isSlider
            });
        },
        toggleCursor: function () {
            postNative({ type: 'TOGGLE_CURSOR' });
        },
        clearCache: function () {
            postNative({ type: 'CLEAR_CACHE' });
        },
        reloadPage: function () {
            postNative({ type: 'RELOAD' });
        }
    };

    function checkCaptchaStatus() {
        var captchaSelectors = [
            '#captcha_container',
            '.captcha_verify_container',
            '.secsdk-captcha-wrapper',
            '.secsdk-captcha-drag-wrapper',
            '[id*="captcha-verify"]',
            '[class*="captcha_verify_container"]',
            'iframe[src*="verify"]',
            'iframe[src*="captcha"]'
        ];

        var container = null;
        var rect = null;
        for (var i = 0; i < captchaSelectors.length; i++) {
            var el = document.querySelector(captchaSelectors[i]);
            if (el) {
                var r = el.getBoundingClientRect();
                if (r.width > 160 && r.height > 120 && r.bottom > 0 && r.right > 0) {
                    container = el;
                    rect = r;
                    break;
                }
            }
        }

        if (container && rect) {
            if (!state.isCaptchaVisible) {
                state.isCaptchaVisible = true;
                closeSideMenu();

                var handle = document.querySelector(
                    '.secsdk-captcha-drag-icon, ' +
                    '.captcha_verify_slide--button, ' +
                    '[class*="drag-icon"], ' +
                    '[class*="slide-btn"], ' +
                    '[class*="slider-button"]'
                );

                var vw = window.innerWidth || 1280;
                var vh = window.innerHeight || 720;
                var targetX = rect.left + rect.width * 0.14;
                var targetY = rect.top + rect.height * 0.80;
                var isSlider = true;

                if (handle) {
                    var hr = handle.getBoundingClientRect();
                    if (hr.width > 10 && hr.height > 10) {
                        targetX = hr.left + hr.width / 2;
                        targetY = hr.top + hr.height / 2;
                    }
                } else {
                    var bodyText = (container.innerText || '');
                    if (bodyText.indexOf('依次点击') !== -1 || bodyText.indexOf('请点击') !== -1) {
                        isSlider = false;
                        targetX = rect.left + rect.width * 0.5;
                        targetY = rect.top + rect.height * 0.5;
                    }
                }

                var ratioX = Math.max(0.05, Math.min(0.95, targetX / vw));
                var ratioY = Math.max(0.05, Math.min(0.95, targetY / vh));

                bridge.syncState();
                bridge.onCaptchaState(true, ratioX, ratioY, isSlider);
            }
        } else if (state.isCaptchaVisible) {
            state.isCaptchaVisible = false;
            bridge.syncState();
            bridge.onCaptchaState(false, 0.5, 0.5, true);
        }
    }

    function getActiveSlide() {
        var active = document.querySelector('[data-e2e="feed-active-video"]') ||
            document.querySelector('.swiper-slide-active');
        return active || document.body;
    }

    function getActiveVideo() {
        var slide = getActiveSlide();
        if (slide) {
            var v = slide.querySelector('video');
            if (v) return v;
        }
        var videos = document.querySelectorAll('video');
        for (var i = 0; i < videos.length; i++) {
            var rect = videos[i].getBoundingClientRect();
            if (rect.width > 100 && rect.height > 100 && rect.top >= -100 && rect.top < window.innerHeight) {
                return videos[i];
            }
        }
        return videos.length > 0 ? videos[0] : null;
    }

    function cleanupInactiveVideos(aggressive) {
        var activeVideo = getActiveVideo();
        var videos = document.querySelectorAll('video');
        for (var i = 0; i < videos.length; i++) {
            var v = videos[i];
            if (v !== activeVideo) {
                try {
                    if (!v.paused) v.pause();
                    v.muted = true;
                    var rect = v.getBoundingClientRect();
                    var farAway = Math.abs(rect.top) > window.innerHeight * 1.5;
                    if (aggressive || farAway) {
                        v.removeAttribute('src');
                        v.load();
                    }
                } catch (e) {}
            } else {
                try {
                    v.muted = false;
                    var targetRate = SPEEDS[state.speedIndex];
                    if (Math.abs(v.playbackRate - targetRate) > 0.01) {
                        v.playbackRate = targetRate;
                    }
                } catch (e) {}
            }
        }
    }

    function purgeMemory(aggressive) {
        cleanupInactiveVideos(true);
        var junkSelectors = [
            '[class*="download-guide"]',
            '[class*="commerce-card"]',
            '[class*="ad-card"]',
            '[class*="shopping-cart"]',
            '[data-e2e="comment-input"]'
        ];
        for (var s = 0; s < junkSelectors.length; s++) {
            var nodes = document.querySelectorAll(junkSelectors[s]);
            for (var n = 0; n < nodes.length; n++) {
                if (nodes[n] && nodes[n].parentNode) {
                    nodes[n].parentNode.removeChild(nodes[n]);
                }
            }
        }
        if (aggressive) {
            var slides = document.querySelectorAll('.swiper-slide');
            var active = getActiveSlide();
            if (slides.length > 8) {
                var removed = 0;
                for (var k = 0; k < slides.length && removed < slides.length - 5; k++) {
                    if (slides[k] !== active && !slides[k].classList.contains('swiper-slide-next')) {
                        var rect = slides[k].getBoundingClientRect();
                        if (rect.bottom < -window.innerHeight) {
                            slides[k].innerHTML = '';
                            removed++;
                        }
                    }
                }
            }
        }
    }

    function checkAndSkipUnwantedFeed() {
        if (state.isSubPage || state.isLoginPage || state.isCaptchaVisible) return;
        var now = Date.now();
        if (now - state.lastSkipTime < 900) return;

        var slide = getActiveSlide();
        if (!slide || slide === document.body) return;

        var text = (slide.innerText || '').slice(0, 300);
        var isLive = !!(
            slide.querySelector('[data-e2e="feed-live-tag"]') ||
            slide.querySelector('[class*="live-tag"]') ||
            slide.querySelector('[class*="live-player"]') ||
            text.indexOf('点击进入直播间') !== -1 ||
            text.indexOf('直播中') !== -1
        );

        var isAd = !!(
            slide.querySelector('[class*="ad-tag"]') ||
            slide.querySelector('[data-e2e="ad-label"]') ||
            (text.indexOf('广告') !== -1 && text.indexOf('查看详情') !== -1)
        );

        var isPhotoCarousel = state.skipPhotoMode && !!(
            slide.querySelector('[class*="image-slider"]') ||
            slide.querySelector('[class*="note-slider"]')
        ) && !slide.querySelector('video');

        if (isLive || isAd || isPhotoCarousel) {
            state.consecutiveSkips++;
            if (state.consecutiveSkips > 5) return;
            state.lastSkipTime = now;
            var reason = isLive ? '直播卡片' : (isAd ? '广告内容' : '图文轮播');
            bridge.toast('已自动跳过' + reason);
            switchVideo('DOWN');
        } else if (getActiveVideo()) {
            state.consecutiveSkips = 0;
        }
    }

    function checkLoginStatus() {
        if (state.isCaptchaVisible) return;

        var loginModal = document.querySelector('#login-full-panel') ||
            document.querySelector('[id*="login-pannel"]') ||
            document.querySelector('[class*="web-login-scan-code"]') ||
            document.querySelector('[class*="login-modal"]');

        var isVisibleModal = false;
        if (loginModal) {
            var r = loginModal.getBoundingClientRect();
            isVisibleModal = (r.width > 120 && r.height > 120);
        }

        var hasUserAvatar = !!document.querySelector('[data-e2e="user-avatar"], [data-e2e="douyin-header-avatar"]');
        var loginBtn = document.querySelector('[data-e2e="login-button"], button[class*="login-button"]');

        if (!hasUserAvatar && !isVisibleModal && loginBtn) {
            try { loginBtn.click(); } catch (e) {}
        }

        if (isVisibleModal) {
            if (!state.isLoginPage) {
                state.isLoginPage = true;
                document.documentElement.classList.add('tv-login-mode');
                ensureLoginBanner(true);
                var qrTab = document.querySelector('[aria-label*="扫码"], [class*="qrcode-tab"], [class*="scan-tab"]');
                if (qrTab) { try { qrTab.click(); } catch (e) {} }
                if (state.wasLoggedIn) {
                    bridge.onLoginInvalid();
                }
                bridge.syncState();
            }
        } else {
            if (state.isLoginPage) {
                state.isLoginPage = false;
                document.documentElement.classList.remove('tv-login-mode');
                ensureLoginBanner(false);
                if (hasUserAvatar) {
                    state.wasLoggedIn = true;
                    bridge.onLoginSuccess();
                }
                bridge.syncState();
            } else if (hasUserAvatar && !state.wasLoggedIn) {
                state.wasLoggedIn = true;
                bridge.onLoginSuccess();
            }
        }
    }

    function ensureLoginBanner(show) {
        var banner = document.getElementById('tv-login-banner');
        if (show) {
            if (!banner) {
                banner = document.createElement('div');
                banner.id = 'tv-login-banner';
                banner.innerText = '手机抖音扫码登录 · 【确认】刷新二维码 · 遇验证滑块按【菜单】启光标';
                document.body.appendChild(banner);
            }
            banner.style.display = 'block';
        } else if (banner) {
            banner.style.display = 'none';
        }
    }

    function refreshQrCode() {
        var refreshBtn = document.querySelector(
            '[class*="qrcode"] [class*="refresh"], ' +
            '[class*="scan-code"] button, ' +
            '[class*="expired"]'
        );
        if (refreshBtn) {
            refreshBtn.click();
            bridge.toast('正在刷新登录二维码...');
        } else {
            bridge.toast('正在重新加载二维码...');
            bridge.reloadPage();
        }
    }

    function switchVideo(direction) {
        var isDown = (direction === 'DOWN');
        var btn = document.querySelector(
            isDown ? '[data-e2e="video-switch-next-arrow"]' : '[data-e2e="video-switch-prev-arrow"]'
        );
        if (btn) {
            btn.click();
        } else {
            var evInit = {
                key: isDown ? 'ArrowDown' : 'ArrowUp',
                code: isDown ? 'ArrowDown' : 'ArrowUp',
                keyCode: isDown ? 40 : 38,
                which: isDown ? 40 : 38,
                bubbles: true,
                cancelable: true
            };
            document.dispatchEvent(new KeyboardEvent('keydown', evInit));
            window.dispatchEvent(new KeyboardEvent('keydown', evInit));
            var slide = getActiveSlide();
            if (slide && typeof WheelEvent !== 'undefined') {
                slide.dispatchEvent(new WheelEvent('wheel', {
                    deltaY: isDown ? 180 : -180,
                    bubbles: true,
                    cancelable: true
                }));
            }
        }

        setTimeout(function () {
            cleanupInactiveVideos(false);
            var v = getActiveVideo();
            if (v && v.paused) {
                try { v.play(); } catch (e) {}
            }
            if (state.isMenuOpen) {
                refreshMenuStates();
                syncCommentsToSidePanel();
            }
        }, 380);
    }

    function togglePlayPause() {
        var v = getActiveVideo();
        if (!v) return;
        if (v.paused) {
            try { v.play(); } catch (e) {}
            bridge.toast('继续播放');
        } else {
            v.pause();
            bridge.toast('已暂停');
        }
        refreshMenuStates();
    }

    function seekVideo(deltaSeconds) {
        var v = getActiveVideo();
        if (!v || !v.duration || isNaN(v.duration)) return;
        var nextTime = Math.max(0, Math.min(v.duration - 0.5, v.currentTime + deltaSeconds));
        v.currentTime = nextTime;
        showSeekOsd(nextTime, v.duration, deltaSeconds > 0 ? '快进 ' + deltaSeconds + 's' : '快退 ' + Math.abs(deltaSeconds) + 's');
    }

    function formatTime(sec) {
        var s = Math.floor(sec || 0);
        var m = Math.floor(s / 60);
        var r = s % 60;
        return (m < 10 ? '0' + m : '' + m) + ':' + (r < 10 ? '0' + r : '' + r);
    }

    function showSeekOsd(cur, dur, label) {
        var osd = document.getElementById('tv-seek-osd');
        if (!osd) {
            osd = document.createElement('div');
            osd.id = 'tv-seek-osd';
            osd.innerHTML =
                '<div class="tv-osd-header">' +
                '  <span id="tv-osd-label"></span>' +
                '  <span id="tv-osd-time"></span>' +
                '</div>' +
                '<div class="tv-osd-track"><div id="tv-osd-fill"></div></div>';
            document.body.appendChild(osd);
        }
        document.getElementById('tv-osd-label').innerText = label;
        document.getElementById('tv-osd-time').innerText = formatTime(cur) + ' / ' + formatTime(dur);
        var pct = dur > 0 ? Math.min(100, Math.max(0, (cur / dur) * 100)) : 0;
        document.getElementById('tv-osd-fill').style.width = pct.toFixed(1) + '%';
        osd.classList.add('visible');

        if (state.osdTimer) clearTimeout(state.osdTimer);
        state.osdTimer = setTimeout(function () {
            osd.classList.remove('visible');
        }, 2000);
    }

    function triggerSlideAction(type) {
        var slide = getActiveSlide();
        var selectorMap = {
            like: '[data-e2e="video-player-digg"], [class*="digg"]',
            follow: '[data-e2e="feed-follow-icon"], [class*="follow-icon"]',
            collect: '[data-e2e="video-player-collect"], [class*="collect"]',
            author: '[data-e2e="feed-video-nickname"], [data-e2e="video-player-avatar"] a, a[href*="/user/"]',
            comment: '[data-e2e="feed-comment-icon"]'
        };
        var el = slide ? slide.querySelector(selectorMap[type]) : null;
        if (!el) el = document.querySelector(selectorMap[type]);
        if (el) {
            el.click();
            setTimeout(refreshMenuStates, 250);
            return true;
        }
        return false;
    }

    function openAuthorProfile() {
        closeSideMenu();
        var slide = getActiveSlide();
        var link = slide ? slide.querySelector('a[href*="/user/"]') : null;
        if (link && link.href) {
            window.location.href = link.href;
        } else if (!triggerSlideAction('author')) {
            bridge.toast('未找到当前作者主页入口');
        }
    }

    function openMyProfile() {
        closeSideMenu();
        window.location.href = 'https://www.douyin.com/user/self?showTab=like';
    }

    function applyDanmakuSetting() {
        var danmakuNodes = document.querySelectorAll('.xgplayer-danmu, [class*="danmu-wrap"], [class*="danmaku"]');
        for (var i = 0; i < danmakuNodes.length; i++) {
            danmakuNodes[i].style.display = state.danmakuEnabled ? '' : 'none';
        }
    }

    function applyQualityPreference(label) {
        try {
            localStorage.setItem('douyin_tv_preferred_quality', label);
            var items = document.querySelectorAll('.xgplayer-definition li, [class*="gear"] [class*="item"]');
            for (var i = 0; i < items.length; i++) {
                var txt = items[i].innerText || '';
                if (txt.indexOf(label.replace('P', '')) !== -1 || (label === '智能' && txt.indexOf('智能') !== -1)) {
                    items[i].click();
                    break;
                }
            }
        } catch (e) {}
    }

    function buildSidePanel() {
        if (document.getElementById('tv-side-panel')) return;

        var panel = document.createElement('div');
        panel.id = 'tv-side-panel';
        panel.innerHTML =
            '<div class="tv-section-title">快捷互动</div>' +
            '<div class="tv-action-grid" id="tv-zone-actions">' +
            '  <div class="tv-btn" data-act="like">❤ 点赞</div>' +
            '  <div class="tv-btn" data-act="follow">+ 关注</div>' +
            '  <div class="tv-btn" data-act="collect">★ 收藏</div>' +
            '  <div class="tv-btn" data-act="playpause">⏸ 暂停</div>' +
            '  <div class="tv-btn" data-act="author">作者主页</div>' +
            '  <div class="tv-btn" data-act="mine">我的主页</div>' +
            '</div>' +
            '<div class="tv-section-title">播放设置与兜底工具</div>' +
            '<div class="tv-setting-grid" id="tv-zone-settings">' +
            '  <div class="tv-btn" data-act="danmaku">弹幕：开</div>' +
            '  <div class="tv-btn" data-act="speed">倍速：1.0x</div>' +
            '  <div class="tv-btn" data-act="quality">画质：720P</div>' +
            '  <div class="tv-btn" data-act="clearcache">🧹 清缓存</div>' +
            '  <div class="tv-btn" data-act="cursor">🖱 虚拟光标</div>' +
            '  <div class="tv-btn" data-act="reload">⟳ 刷新页面</div>' +
            '</div>' +
            '<div class="tv-section-title">热门评论（方向键浏览 · 仅看模式）</div>' +
            '<div id="tv-comment-list"><div class="tv-comment-empty">正在加载评论...</div></div>';

        document.body.appendChild(panel);
    }

    function openSideMenu() {
        buildSidePanel();
        state.isMenuOpen = true;
        state.menuFocusZone = 'actions';
        state.menuFocusIdx = 0;
        document.documentElement.classList.add('tv-menu-open');

        ensureNativeCommentsLoaded();
        refreshMenuStates();
        syncCommentsToSidePanel();
        updateMenuFocusVisual();
        bridge.syncState();

        if (state.commentSyncTimer) clearInterval(state.commentSyncTimer);
        state.commentSyncTimer = setInterval(syncCommentsToSidePanel, 1500);
    }

    function closeSideMenu() {
        state.isMenuOpen = false;
        document.documentElement.classList.remove('tv-menu-open');
        if (state.commentSyncTimer) {
            clearInterval(state.commentSyncTimer);
            state.commentSyncTimer = null;
        }
        var closeBtn = document.querySelector('[data-e2e="comment-close-btn"], .dy-comment-close');
        if (closeBtn) { try { closeBtn.click(); } catch (e) {} }
        bridge.syncState();
    }

    function ensureNativeCommentsLoaded() {
        var existing = document.querySelectorAll('[data-e2e="comment-item"]');
        if (existing.length === 0) {
            triggerSlideAction('comment');
        }
    }

    function syncCommentsToSidePanel() {
        var container = document.getElementById('tv-comment-list');
        if (!container) return;

        var rawItems = document.querySelectorAll('[data-e2e="comment-item"]');
        if (rawItems.length === 0) {
            rawItems = document.querySelectorAll('[class*="comment-mainContent"] > div');
        }

        if (rawItems.length === 0) {
            if (!container.querySelector('.tv-comment-item')) {
                container.innerHTML = '<div class="tv-comment-empty">暂无评论或正在加载中...</div>';
            }
            return;
        }

        var currentRendered = container.querySelectorAll('.tv-comment-item').length;
        var limit = Math.min(rawItems.length, 40);
        if (currentRendered === limit && limit > 0) return;

        var html = '';
        for (var i = 0; i < limit; i++) {
            var item = rawItems[i];
            var authorEl = item.querySelector('a, [class*="user-name"], [class*="author"]');
            var textEl = item.querySelector('[class*="comment-text"], p, span[class*="desc"]');
            var likeEl = item.querySelector('[class*="digg-count"], [class*="like-count"]');

            var author = authorEl ? (authorEl.innerText || '').trim().slice(0, 18) : '抖音用户';
            var content = textEl ? (textEl.innerText || '').trim() : (item.innerText || '').trim().slice(0, 120);
            var likes = likeEl ? (likeEl.innerText || '').trim() : '';

            if (!content) continue;
            html +=
                '<div class="tv-comment-item" data-idx="' + i + '">' +
                '  <div class="tv-comment-author">' +
                '    <span>' + escapeHtml(author) + '</span>' +
                '    <span class="tv-comment-likes">' + (likes ? '❤ ' + escapeHtml(likes) : '') + '</span>' +
                '  </div>' +
                '  <div class="tv-comment-text">' + escapeHtml(content) + '</div>' +
                '</div>';
        }

        container.innerHTML = html || '<div class="tv-comment-empty">暂无评论</div>';
        if (state.menuFocusZone === 'comments') {
            updateMenuFocusVisual();
        }
    }

    function escapeHtml(str) {
        return String(str)
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;');
    }

    function refreshMenuStates() {
        var panel = document.getElementById('tv-side-panel');
        if (!panel) return;

        var v = getActiveVideo();
        var playBtn = panel.querySelector('[data-act="playpause"]');
        if (playBtn) playBtn.innerText = (v && v.paused) ? '▶ 播放' : '⏸ 暂停';

        var danmakuBtn = panel.querySelector('[data-act="danmaku"]');
        if (danmakuBtn) danmakuBtn.innerText = '弹幕：' + (state.danmakuEnabled ? '开' : '关');

        var speedBtn = panel.querySelector('[data-act="speed"]');
        if (speedBtn) speedBtn.innerText = '倍速：' + SPEEDS[state.speedIndex] + 'x';

        var qualityBtn = panel.querySelector('[data-act="quality"]');
        if (qualityBtn) qualityBtn.innerText = '画质：' + QUALITIES[state.qualityIndex];

        var slide = getActiveSlide();
        var likeBtn = panel.querySelector('[data-act="like"]');
        var rawLike = slide ? slide.querySelector('[data-e2e="video-player-digg"]') : null;
        if (likeBtn && rawLike) {
            var liked = rawLike.getAttribute('data-e2e-state') === 'video-player-is-digged';
            likeBtn.classList.toggle('tv-active-state', liked);
            likeBtn.innerText = liked ? '❤ 已赞' : '❤ 点赞';
        }
    }

    function getZoneItems(zone) {
        if (zone === 'actions') return document.querySelectorAll('#tv-zone-actions .tv-btn');
        if (zone === 'settings') return document.querySelectorAll('#tv-zone-settings .tv-btn');
        return document.querySelectorAll('#tv-comment-list .tv-comment-item');
    }

    function updateMenuFocusVisual() {
        var all = document.querySelectorAll('#tv-side-panel .tv-focused');
        for (var i = 0; i < all.length; i++) {
            all[i].classList.remove('tv-focused');
        }
        var items = getZoneItems(state.menuFocusZone);
        if (items.length === 0) return;
        if (state.menuFocusIdx >= items.length) state.menuFocusIdx = items.length - 1;
        if (state.menuFocusIdx < 0) state.menuFocusIdx = 0;

        var target = items[state.menuFocusIdx];
        target.classList.add('tv-focused');
        if (state.menuFocusZone === 'comments') {
            try { target.scrollIntoView({ behavior: 'auto', block: 'nearest' }); } catch (e) { target.scrollIntoView(false); }
            if (state.menuFocusIdx >= items.length - 2) {
                var rawList = document.querySelector('[data-e2e="comment-list"]');
                if (rawList) rawList.scrollTop += 600;
            }
        }
    }

    function handleMenuKey(key) {
        if (key === 'BACK' || key === 'MENU') {
            closeSideMenu();
            return;
        }

        var items = getZoneItems(state.menuFocusZone);

        if (key === 'OK') {
            var current = items[state.menuFocusIdx];
            if (!current) return;
            executeMenuAction(current.getAttribute('data-act'));
            return;
        }

        if (state.menuFocusZone === 'actions' || state.menuFocusZone === 'settings') {
            var isActions = (state.menuFocusZone === 'actions');
            if (key === 'LEFT' && state.menuFocusIdx % 3 > 0) state.menuFocusIdx--;
            else if (key === 'RIGHT' && state.menuFocusIdx % 3 < 2 && state.menuFocusIdx + 1 < items.length) state.menuFocusIdx++;
            else if (key === 'UP') {
                if (state.menuFocusIdx >= 3) {
                    state.menuFocusIdx -= 3;
                } else if (!isActions) {
                    state.menuFocusZone = 'actions';
                    state.menuFocusIdx = 3 + (state.menuFocusIdx % 3);
                }
            } else if (key === 'DOWN') {
                if (state.menuFocusIdx + 3 < items.length) {
                    state.menuFocusIdx += 3;
                } else if (isActions) {
                    state.menuFocusZone = 'settings';
                    state.menuFocusIdx = state.menuFocusIdx % 3;
                } else {
                    var commentItems = getZoneItems('comments');
                    if (commentItems.length > 0) {
                        state.menuFocusZone = 'comments';
                        state.menuFocusIdx = 0;
                    }
                }
            }
        } else if (state.menuFocusZone === 'comments') {
            if (key === 'UP') {
                if (state.menuFocusIdx > 0) {
                    state.menuFocusIdx--;
                } else {
                    state.menuFocusZone = 'settings';
                    state.menuFocusIdx = 3;
                }
            } else if (key === 'DOWN') {
                if (state.menuFocusIdx < items.length - 1) state.menuFocusIdx++;
            } else if (key === 'LEFT') {
                state.menuFocusZone = 'settings';
                state.menuFocusIdx = 0;
            }
        }
        updateMenuFocusVisual();
    }

    function executeMenuAction(act) {
        if (!act) return;
        switch (act) {
            case 'like':
                triggerSlideAction('like');
                break;
            case 'follow':
                triggerSlideAction('follow');
                bridge.toast('已切换关注状态');
                break;
            case 'collect':
                triggerSlideAction('collect');
                bridge.toast('已切换收藏状态');
                break;
            case 'playpause':
                togglePlayPause();
                break;
            case 'author':
                openAuthorProfile();
                break;
            case 'mine':
                openMyProfile();
                break;
            case 'danmaku':
                state.danmakuEnabled = !state.danmakuEnabled;
                applyDanmakuSetting();
                refreshMenuStates();
                bridge.toast(state.danmakuEnabled ? '弹幕已开启' : '弹幕已关闭');
                break;
            case 'speed':
                state.speedIndex = (state.speedIndex + 1) % SPEEDS.length;
                var v = getActiveVideo();
                if (v) v.playbackRate = SPEEDS[state.speedIndex];
                refreshMenuStates();
                bridge.toast('播放倍速：' + SPEEDS[state.speedIndex] + 'x');
                break;
            case 'quality':
                state.qualityIndex = (state.qualityIndex + 1) % QUALITIES.length;
                applyQualityPreference(QUALITIES[state.qualityIndex]);
                refreshMenuStates();
                bridge.toast('画质偏好：' + QUALITIES[state.qualityIndex]);
                break;
            case 'clearcache':
                closeSideMenu();
                bridge.clearCache();
                break;
            case 'cursor':
                closeSideMenu();
                bridge.toggleCursor();
                break;
            case 'reload':
                closeSideMenu();
                bridge.reloadPage();
                break;
        }
    }

    function detectRouteMode() {
        var path = window.location.pathname || '/';
        var isUserPage = path.indexOf('/user/') !== -1;
        state.isSubPage = isUserPage;

        if (isUserPage) {
            document.documentElement.classList.remove('tv-player-mode');
            document.documentElement.classList.add('tv-subpage-mode');
            closeSideMenu();
            ensureSubPageBar(true);
            updateSubPageFocusVisual();
        } else {
            document.documentElement.classList.remove('tv-subpage-mode');
            document.documentElement.classList.add('tv-player-mode');
            ensureSubPageBar(false);
        }
        bridge.syncState();
    }

    function ensureSubPageBar(show) {
        var bar = document.getElementById('tv-subpage-bar');
        if (show) {
            if (!bar) {
                bar = document.createElement('div');
                bar.id = 'tv-subpage-bar';
                bar.innerHTML =
                    '<div class="tv-subpage-tab" data-subact="back-home">← 返回推荐</div>' +
                    '<div class="tv-subpage-tab" data-subact="tab-post">作品</div>' +
                    '<div class="tv-subpage-tab" data-subact="tab-like">喜欢</div>' +
                    '<div class="tv-subpage-tab" data-subact="tab-collect">收藏</div>';
                document.body.appendChild(bar);
            }
            bar.style.display = 'flex';
        } else if (bar) {
            bar.style.display = 'none';
        }
    }

    function getSubPageCards() {
        return document.querySelectorAll('[data-e2e="user-post-list"] li a, [data-e2e="user-like-list"] li a, ul[class*="video-list"] li a');
    }

    function updateSubPageFocusVisual() {
        var prev = document.querySelectorAll('.tv-focused, .tv-card-focused');
        for (var i = 0; i < prev.length; i++) {
            prev[i].classList.remove('tv-focused');
            prev[i].classList.remove('tv-card-focused');
        }
        if (state.subPageFocusZone === 'tabs') {
            var tabs = document.querySelectorAll('#tv-subpage-bar .tv-subpage-tab');
            if (tabs[state.subPageTabIdx]) tabs[state.subPageTabIdx].classList.add('tv-focused');
        } else {
            var cards = getSubPageCards();
            if (cards.length > 0) {
                if (state.subPageGridIdx >= cards.length) state.subPageGridIdx = cards.length - 1;
                var card = cards[state.subPageGridIdx];
                card.classList.add('tv-card-focused');
                try { card.scrollIntoView({ behavior: 'auto', block: 'center' }); } catch (e) { card.scrollIntoView(false); }
            }
        }
    }

    function handleSubPageKey(key) {
        if (key === 'BACK') {
            window.location.href = 'https://www.douyin.com/?recommend=1';
            return;
        }
        var tabs = document.querySelectorAll('#tv-subpage-bar .tv-subpage-tab');
        var cards = getSubPageCards();

        if (state.subPageFocusZone === 'tabs') {
            if (key === 'LEFT' && state.subPageTabIdx > 0) state.subPageTabIdx--;
            else if (key === 'RIGHT' && state.subPageTabIdx < tabs.length - 1) state.subPageTabIdx++;
            else if (key === 'DOWN' && cards.length > 0) {
                state.subPageFocusZone = 'grid';
                state.subPageGridIdx = 0;
            } else if (key === 'OK') {
                var act = tabs[state.subPageTabIdx].getAttribute('data-subact');
                if (act === 'back-home') window.location.href = 'https://www.douyin.com/?recommend=1';
                else if (act === 'tab-post') clickNativeProfileTab('作品');
                else if (act === 'tab-like') clickNativeProfileTab('喜欢');
                else if (act === 'tab-collect') clickNativeProfileTab('收藏');
            }
        } else {
            var cols = 4;
            if (key === 'LEFT' && state.subPageGridIdx > 0) state.subPageGridIdx--;
            else if (key === 'RIGHT' && state.subPageGridIdx < cards.length - 1) state.subPageGridIdx++;
            else if (key === 'UP') {
                if (state.subPageGridIdx >= cols) state.subPageGridIdx -= cols;
                else state.subPageFocusZone = 'tabs';
            } else if (key === 'DOWN') {
                if (state.subPageGridIdx + cols < cards.length) state.subPageGridIdx += cols;
            } else if (key === 'OK') {
                if (cards[state.subPageGridIdx]) cards[state.subPageGridIdx].click();
            }
        }
        updateSubPageFocusVisual();
    }

    function clickNativeProfileTab(keyword) {
        var candidates = document.querySelectorAll('[data-e2e="user-tab-count"], [role="tab"], [class*="tab-item"]');
        for (var i = 0; i < candidates.length; i++) {
            if ((candidates[i].innerText || '').indexOf(keyword) !== -1) {
                candidates[i].click();
                bridge.toast('已切换到：' + keyword);
                return;
            }
        }
        if (window.location.pathname.indexOf('/user/self') !== -1) {
            var map = { '作品': 'post', '喜欢': 'like', '收藏': 'favorite_collection' };
            window.location.href = 'https://www.douyin.com/user/self?showTab=' + (map[keyword] || 'post');
        }
    }

    function onKey(key) {
        if (state.isLoginPage) {
            if (key === 'OK') refreshQrCode();
            return;
        }
        if (state.isSubPage) {
            handleSubPageKey(key);
            return;
        }
        if (state.isMenuOpen) {
            handleMenuKey(key);
            return;
        }

        switch (key) {
            case 'UP':
                switchVideo('UP');
                break;
            case 'DOWN':
                switchVideo('DOWN');
                break;
            case 'LEFT':
                seekVideo(-SEEK_STEP_SECONDS);
                break;
            case 'RIGHT':
                seekVideo(SEEK_STEP_SECONDS);
                break;
            case 'OK':
            case 'MENU':
                openSideMenu();
                break;
            case 'PLAY_PAUSE':
                togglePlayPause();
                break;
        }
    }

    function hookHistory() {
        var origPush = history.pushState;
        var origReplace = history.replaceState;
        history.pushState = function () {
            var res = origPush.apply(this, arguments);
            setTimeout(detectRouteMode, 200);
            return res;
        };
        history.replaceState = function () {
            var res = origReplace.apply(this, arguments);
            setTimeout(detectRouteMode, 200);
            return res;
        };
        window.addEventListener('popstate', function () {
            setTimeout(detectRouteMode, 200);
        });
    }

    function startWatchdog() {
        var debounceTimer = null;
        var observer = new MutationObserver(function () {
            if (debounceTimer) return;
            debounceTimer = setTimeout(function () {
                debounceTimer = null;
                checkCaptchaStatus();
                checkLoginStatus();
                checkAndSkipUnwantedFeed();
                applyDanmakuSetting();
                cleanupInactiveVideos(false);
            }, 400);
        });

        observer.observe(document.documentElement, {
            childList: true,
            subtree: true
        });

        setInterval(function () {
            var p = window.location.pathname || '/';
            if (p !== state.lastPathname) {
                state.lastPathname = p;
                detectRouteMode();
            }
        }, 600);

        setInterval(function () {
            purgeMemory(false);
        }, 45000);
    }

    connectNativeBridge();
    state.lastPathname = window.location.pathname || '/';
    detectRouteMode();
    checkCaptchaStatus();
    checkLoginStatus();
    applyQualityPreference(QUALITIES[state.qualityIndex]);
    startWatchdog();
})();
