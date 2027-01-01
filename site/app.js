(function () {
    "use strict";

    var REPO = "YukiHimeno/Renako";
    var FALLBACK_TAG = "v27.1.2.1";
    var FALLBACK_VERSION = "27.1.2.1";
    var FALLBACK_PKG_VERSION = "27.1.21";
    var FALLBACK_BASE = "https://github.com/" + REPO + "/releases/download/" + FALLBACK_TAG + "/";
    var FALLBACK_RELEASE_URL = "https://github.com/" + REPO + "/releases/tag/" + FALLBACK_TAG;

    var FALLBACK_ASSETS = {
        deb: FALLBACK_BASE + "renako_" + FALLBACK_PKG_VERSION + "-1_amd64.deb",
        rpm: FALLBACK_BASE + "renako-" + FALLBACK_PKG_VERSION + "-1.x86_64.rpm",
        appimage: FALLBACK_BASE + "Renako-" + FALLBACK_VERSION + "-x86_64.AppImage",
        flatpak: FALLBACK_BASE + "Renako-" + FALLBACK_VERSION + "-x86_64.flatpak",
        msi: FALLBACK_BASE + "Renako-" + FALLBACK_PKG_VERSION + ".msi",
        zip: FALLBACK_BASE + "Renako-windows-x64-portable.zip",
        apk: FALLBACK_BASE + "Renako-" + FALLBACK_VERSION + "-android-signed.apk"
    };

    /* 1. Theme Toggle (Mochi Light / Dark) */
    function getPreferredTheme() {
        var saved = localStorage.getItem("renako-site-theme");
        if (saved === "dark" || saved === "light") return saved;
        return window.matchMedia && window.matchMedia("(prefers-color-scheme: dark)").matches ? "dark" : "light";
    }

    function applyTheme(theme) {
        document.documentElement.setAttribute("data-theme", theme);
        localStorage.setItem("renako-site-theme", theme);
        var sunIcon = document.getElementById("icon-sun");
        var moonIcon = document.getElementById("icon-moon");
        if (sunIcon && moonIcon) {
            sunIcon.style.display = theme === "dark" ? "block" : "none";
            moonIcon.style.display = theme === "dark" ? "none" : "block";
        }
    }

    applyTheme(getPreferredTheme());

    var themeBtn = document.getElementById("theme-toggle");
    if (themeBtn) {
        themeBtn.addEventListener("click", function () {
            var current = document.documentElement.getAttribute("data-theme") === "dark" ? "dark" : "light";
            applyTheme(current === "dark" ? "light" : "dark");
        });
    }

    /* 2. OS Auto-Detection (Linux / Windows / Android) */
    function detectOS() {
        var ua = (navigator.userAgent || "").toLowerCase();
        if (ua.indexOf("android") !== -1) return "android";
        if (ua.indexOf("windows") !== -1 || ua.indexOf("win64") !== -1 || ua.indexOf("win32") !== -1) return "windows";
        if (ua.indexOf("linux") !== -1 || ua.indexOf("x11") !== -1) return "linux";
        return "linux";
    }

    var detectedOS = detectOS();
    var osLabels = {
        linux: "已识别当前系统: Linux (提供 deb / rpm / AppImage / flatpak)",
        windows: "已识别当前系统: Windows (提供 msi 安装包 / 便携版 zip)",
        android: "已识别当前系统: Android (提供固定签名 apk)"
    };
    var osCtaLabels = {
        linux: "下载 Linux 版",
        windows: "下载 Windows 版",
        android: "下载 Android 版"
    };

    var osLabelEl = document.getElementById("detected-os-label");
    if (osLabelEl) {
        osLabelEl.textContent = osLabels[detectedOS] || osLabels.linux;
    }
    var heroDownloadText = document.getElementById("hero-download-text");
    if (heroDownloadText) {
        heroDownloadText.textContent = osCtaLabels[detectedOS] || "立即下载 Renako";
    }
    var detectedCard = document.getElementById("platform-" + detectedOS);
    if (detectedCard) {
        detectedCard.classList.add("is-detected");
    }

    /* 3. Hero Workspace Interactive Tabs */
    function activateWorkspaceTab(tabName) {
        var tabs = document.querySelectorAll("[data-ws-tab]");
        var panels = document.querySelectorAll("[data-ws-panel]");
        var notes = document.querySelectorAll("[data-ws-note]");
        tabs.forEach(function (el) {
            el.classList.toggle("active", el.getAttribute("data-ws-tab") === tabName);
        });
        panels.forEach(function (el) {
            el.classList.toggle("active", el.getAttribute("data-ws-panel") === tabName);
        });
        notes.forEach(function (el) {
            el.classList.toggle("active", el.getAttribute("data-ws-note") === tabName);
        });
        var modeStatus = document.getElementById("ws-mode-status");
        if (modeStatus) {
            var map = { folio: "笺纸 Folio", canvas: "绘板 Canvas", grid: "算表 Grid" };
            modeStatus.textContent = "模式: " + (map[tabName] || "笺纸 Folio") + " | Automerge CRDT 就绪";
        }
    }

    document.querySelectorAll("[data-ws-tab]").forEach(function (btn) {
        btn.addEventListener("click", function () {
            activateWorkspaceTab(btn.getAttribute("data-ws-tab"));
        });
    });
    document.querySelectorAll("[data-ws-note]").forEach(function (btn) {
        btn.addEventListener("click", function () {
            activateWorkspaceTab(btn.getAttribute("data-ws-note"));
        });
    });

    /* 4. Scroll-Driven Reveal Observer */
    if ("IntersectionObserver" in window) {
        var revealObserver = new IntersectionObserver(function (entries) {
            entries.forEach(function (entry) {
                if (entry.isIntersecting) {
                    entry.target.classList.add("is-visible");
                    revealObserver.unobserve(entry.target);
                }
            });
        }, { threshold: 0.12 });

        document.querySelectorAll(".reveal").forEach(function (el) {
            revealObserver.observe(el);
        });
    } else {
        document.querySelectorAll(".reveal").forEach(function (el) {
            el.classList.add("is-visible");
        });
    }

    /* 5. Compose Multiplatform Web Demo Launcher with WasmGC Check */
    function supportsWasmGC() {
        try {
            if (typeof WebAssembly !== "object" || typeof WebAssembly.validate !== "function") return false;
            var probe = new Uint8Array([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00, 0x01, 0x05, 0x01, 0x5f, 0x00, 0x01, 0x7f]);
            return WebAssembly.validate(probe);
        } catch (e) {
            return false;
        }
    }

    var launchDemoBtn = document.getElementById("launch-inline-demo");
    var demoPlaceholder = document.getElementById("demo-placeholder");
    var demoViewport = document.getElementById("demo-viewport");

    if (launchDemoBtn && demoPlaceholder && demoViewport) {
        if (!supportsWasmGC()) {
            var hint = document.getElementById("demo-wasm-hint");
            if (hint) {
                hint.textContent = "当前浏览器暂不支持 WebAssembly GC，请升级至 Chrome 119+ / Edge 119+ / Firefox 120+ / Safari 18.2+，或直接下载原生客户端。";
            }
        }
        launchDemoBtn.addEventListener("click", function () {
            var iframe = document.createElement("iframe");
            iframe.src = "demo/index.html";
            iframe.title = "Renako Compose Web Demo";
            iframe.className = "demo-iframe";
            demoPlaceholder.style.display = "none";
            demoViewport.appendChild(iframe);
        });
    }

    /* 6. GitHub Releases Auto-Fetch with v27.1.1.3 Fallback */
    function applyReleaseData(tagName, releaseUrl, assets) {
        var tagEl = document.getElementById("release-version-tag");
        if (tagEl) tagEl.textContent = tagName;

        var notesLink = document.getElementById("release-notes-link");
        if (notesLink) notesLink.href = releaseUrl;

        var map = {
            "dl-deb": assets.deb,
            "dl-rpm": assets.rpm,
            "dl-appimage": assets.appimage,
            "dl-flatpak": assets.flatpak,
            "dl-msi": assets.msi,
            "dl-zip": assets.zip,
            "dl-apk": assets.apk
        };

        Object.keys(map).forEach(function (id) {
            var a = document.getElementById(id);
            if (a && map[id]) {
                a.href = map[id];
            }
        });
    }

    // Apply v27.1.1.3 fallback immediately so links always work even offline or rate-limited
    applyReleaseData(FALLBACK_TAG, FALLBACK_RELEASE_URL, FALLBACK_ASSETS);

    fetch("https://api.github.com/repos/" + REPO + "/releases/latest", {
        headers: { "Accept": "application/vnd.github+json" }
    })
        .then(function (res) {
            if (!res.ok) throw new Error("GitHub API status " + res.status);
            return res.json();
        })
        .then(function (data) {
            if (!data || !data.tag_name || !Array.isArray(data.assets)) return;
            var resolved = Object.assign({}, FALLBACK_ASSETS);
            data.assets.forEach(function (asset) {
                var name = (asset.name || "").toLowerCase();
                var url = asset.browser_download_url;
                if (!url) return;
                if (name.endsWith(".deb")) resolved.deb = url;
                else if (name.endsWith(".rpm")) resolved.rpm = url;
                else if (name.endsWith(".appimage")) resolved.appimage = url;
                else if (name.endsWith(".flatpak")) resolved.flatpak = url;
                else if (name.endsWith(".msi")) resolved.msi = url;
                else if (name.endsWith(".zip") && name.indexOf("win") !== -1) resolved.zip = url;
                else if (name.endsWith(".apk")) resolved.apk = url;
            });
            applyReleaseData(data.tag_name, data.html_url || FALLBACK_RELEASE_URL, resolved);
            var sourceEl = document.getElementById("release-source-status");
            if (sourceEl) sourceEl.textContent = "已同步 GitHub Releases 最新版本";
        })
        .catch(function () {
            var sourceEl = document.getElementById("release-source-status");
            if (sourceEl) sourceEl.textContent = "使用内置稳定版链接 (" + FALLBACK_TAG + ")";
        });
})();
