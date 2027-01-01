package com.idmdownloader.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class BravioExtension(
    val id: String,
    val name: String,
    val description: String,
    var enabled: Boolean,
    val isCustom: Boolean = false,
    val script: String = ""
)

object ExtensionsManager {

    private const val PREFS_NAME = "bravio_extensions"
    private const val KEY_ENABLED_PREFIX = "ext_enabled_"
    private const val KEY_CUSTOM_LIST = "custom_scripts"

    private val AD_DOMAINS = listOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "pagead2.googlesyndication.com",
        "adnxs.com",
        "taboola.com",
        "outbrain.com",
        "popads.net",
        "popcash.net",
        "propellerads.com",
        "adsterra.com"
    )

    fun isAdUrl(context: Context, url: String): Boolean {
        if (!isEnabled(context, "adblock")) return false
        val lower = url.lowercase()
        return AD_DOMAINS.any { lower.contains(it) }
    }

    fun isEnabled(context: Context, id: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val defaultOn = id == "adblock" || id == "sponsorblock" || id == "return_dislike"
        return prefs.getBoolean(KEY_ENABLED_PREFIX + id, defaultOn)
    }

    fun setEnabled(context: Context, id: String, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_ENABLED_PREFIX + id, enabled).apply()
    }

    fun getAllExtensions(context: Context): MutableList<BravioExtension> {
        val list = mutableListOf(
            BravioExtension(
                id = "sponsorblock",
                name = "SponsorBlock for YouTube",
                description = "Auto-skip sponsored segments & intros on YouTube",
                enabled = isEnabled(context, "sponsorblock")
            ),
            BravioExtension(
                id = "return_dislike",
                name = "Return YouTube Dislike",
                description = "Shows dislike count on YouTube videos",
                enabled = isEnabled(context, "return_dislike")
            ),
            BravioExtension(
                id = "adblock",
                name = "AdBlock Shield",
                description = "Blocks ads, popups & auto-skips video ads",
                enabled = isEnabled(context, "adblock")
            ),
            BravioExtension(
                id = "dark_web",
                name = "Dark Mode for All Sites",
                description = "Applies dark theme to light websites",
                enabled = isEnabled(context, "dark_web")
            ),
            BravioExtension(
                id = "speed_control",
                name = "Video Speed Controller",
                description = "Adds 1x / 1.5x / 2x floating speed chip on videos",
                enabled = isEnabled(context, "speed_control")
            ),
            BravioExtension(
                id = "popup_blocker",
                name = "Popup / Banner Blocker",
                description = "Hides annoying cookie & promo overlays",
                enabled = isEnabled(context, "popup_blocker")
            )
        )
        list.addAll(getCustomExtensions(context))
        return list
    }

    private fun getCustomExtensions(context: Context): List<BravioExtension> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CUSTOM_LIST, "[]") ?: "[]"
        val out = mutableListOf<BravioExtension>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.getString("id")
                out.add(
                    BravioExtension(
                        id = id,
                        name = obj.getString("name"),
                        description = "Custom Userscript",
                        enabled = prefs.getBoolean(KEY_ENABLED_PREFIX + id, true),
                        isCustom = true,
                        script = obj.getString("script")
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun addCustomExtension(context: Context, name: String, script: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CUSTOM_LIST, "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        val id = "custom_${System.currentTimeMillis()}"
        val obj = JSONObject().apply {
            put("id", id)
            put("name", name.trim().ifBlank { "Custom Script" })
            put("script", script)
        }
        arr.put(obj)
        prefs.edit()
            .putString(KEY_CUSTOM_LIST, arr.toString())
            .putBoolean(KEY_ENABLED_PREFIX + id, true)
            .apply()
    }

    fun removeCustomExtension(context: Context, id: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CUSTOM_LIST, "[]") ?: "[]"
        val oldArr = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        val newArr = JSONArray()
        for (i in 0 until oldArr.length()) {
            val obj = oldArr.getJSONObject(i)
            if (obj.getString("id") != id) newArr.put(obj)
        }
        prefs.edit()
            .putString(KEY_CUSTOM_LIST, newArr.toString())
            .remove(KEY_ENABLED_PREFIX + id)
            .apply()
    }

    fun buildInjectionScript(context: Context): String {
        val sb = StringBuilder()

        if (isEnabled(context, "adblock")) {
            sb.append(
                """
                (function() {
                    if (window.__bravioAdblock) return;
                    window.__bravioAdblock = true;
                    var style = document.createElement('style');
                    style.innerHTML = '.ytp-ad-module, .ytp-ad-overlay-container, ytd-ad-slot-renderer, ytm-ad-slot-renderer, ytm-promoted-sparkles-web-renderer, ytm-companion-slot-renderer, ytm-statement-banner-renderer, ytm-promoted-video-renderer, [id*="google_ads"], .ad-container, .adsbygoogle { display: none !important; }';
                    document.documentElement.appendChild(style);
                    setInterval(function() {
                        var skipBtn = document.querySelector('.ytp-ad-skip-button, .ytp-skip-ad-button, .ytp-ad-skip-button-modern, .ytp-ad-skip-button-text, button[aria-label*="Skip ad"]');
                        if (skipBtn) skipBtn.click();
                        var adContainer = document.querySelector('.ad-showing, .ad-interrupting');
                        if (adContainer) {
                            var adVid = adContainer.querySelector('video') || document.querySelector('video');
                            if (adVid) {
                                adVid.muted = true;
                                if (isFinite(adVid.duration) && adVid.duration > 0) {
                                    adVid.currentTime = adVid.duration;
                                }
                            }
                        }
                    }, 400);
                })();
                """.trimIndent()
            ).append("\n")
        }

        if (isEnabled(context, "sponsorblock")) {
            sb.append(
                """
                (function() {
                    if (!location.hostname.includes('youtube.com')) return;
                    if (window.__bravioSB) return;
                    window.__bravioSB = true;
                    var lastVid = '';
                    var segments = [];
                    function getVidId() {
                        var m = location.search.match(/[?&]v=([^&]+)/);
                        return m ? m[1] : '';
                    }
                    function fetchSegments(vid) {
                        fetch('https://sponsor.ajay.app/api/skipSegments?videoID=' + vid + '&categories=["sponsor","intro","outro","selfpromo"]')
                            .then(function(r) { return r.ok ? r.json() : []; })
                            .then(function(data) { segments = Array.isArray(data) ? data : []; })
                            .catch(function() { segments = []; });
                    }
                    setInterval(function() {
                        var vid = getVidId();
                        if (vid && vid !== lastVid) {
                            lastVid = vid;
                            segments = [];
                            fetchSegments(vid);
                        }
                        var v = document.querySelector('video');
                        if (!v || !segments.length) return;
                        var t = v.currentTime;
                        for (var i = 0; i < segments.length; i++) {
                            var s = segments[i].segment;
                            if (t >= s[0] && t < s[1] - 0.5) {
                                v.currentTime = s[1];
                                break;
                            }
                        }
                    }, 500);
                })();
                """.trimIndent()
            ).append("\n")
        }

        if (isEnabled(context, "return_dislike")) {
            sb.append(
                """
                (function() {
                    if (!location.hostname.includes('youtube.com')) return;
                    if (window.__bravioRYD) return;
                    window.__bravioRYD = true;
                    var lastVid = '';
                    function getVidId() {
                        var m = location.search.match(/[?&]v=([^&]+)/);
                        return m ? m[1] : '';
                    }
                    function formatCount(n) {
                        if (n >= 1000000) return (n/1000000).toFixed(1) + 'M';
                        if (n >= 1000) return (n/1000).toFixed(1) + 'K';
                        return String(n);
                    }
                    function showBadge(text) {
                        var el = document.getElementById('bravio-dislike-badge');
                        if (!el) {
                            el = document.createElement('div');
                            el.id = 'bravio-dislike-badge';
                            el.style.cssText = 'position:fixed;top:64px;right:12px;z-index:999999;background:rgba(32,32,32,0.92);color:#fff;padding:5px 10px;border-radius:16px;font-size:12px;font-weight:bold;border:1px solid #444;pointer-events:none;';
                            document.body.appendChild(el);
                        }
                        el.textContent = '👎 ' + text;
                    }
                    setInterval(function() {
                        var vid = getVidId();
                        if (vid && vid !== lastVid) {
                            lastVid = vid;
                            fetch('https://returnyoutubedislikeapi.com/votes?videoId=' + vid)
                                .then(function(r) { return r.json(); })
                                .then(function(d) {
                                    if (d && typeof d.dislikes === 'number') {
                                        showBadge(formatCount(d.dislikes));
                                    }
                                })
                                .catch(function() {});
                        }
                    }, 1500);
                })();
                """.trimIndent()
            ).append("\n")
        }

        if (isEnabled(context, "dark_web")) {
            sb.append(
                """
                (function() {
                    if (document.getElementById('bravio-dark-web')) return;
                    var s = document.createElement('style');
                    s.id = 'bravio-dark-web';
                    s.innerHTML = 'html { filter: invert(0.92) hue-rotate(180deg) !important; background: #202020 !important; } img, video, picture, canvas, iframe { filter: invert(1) hue-rotate(180deg) !important; }';
                    document.documentElement.appendChild(s);
                })();
                """.trimIndent()
            ).append("\n")
        }

        if (isEnabled(context, "speed_control")) {
            sb.append(
                """
                (function() {
                    if (document.getElementById('bravio-speed-btn')) return;
                    var btn = document.createElement('button');
                    btn.id = 'bravio-speed-btn';
                    var speeds = [1, 1.25, 1.5, 2];
                    var idx = 0;
                    btn.textContent = '1x';
                    btn.style.cssText = 'position:fixed;right:12px;bottom:92px;z-index:999999;background:#202020;color:#fff;border:1px solid #555;border-radius:18px;padding:6px 12px;font-size:12px;font-weight:bold;';
                    btn.onclick = function() {
                        idx = (idx + 1) % speeds.length;
                        var sp = speeds[idx];
                        btn.textContent = sp + 'x';
                        document.querySelectorAll('video').forEach(function(v) { v.playbackRate = sp; });
                    };
                    document.body.appendChild(btn);
                })();
                """.trimIndent()
            ).append("\n")
        }

        if (isEnabled(context, "popup_blocker")) {
            sb.append(
                """
                (function() {
                    var s = document.createElement('style');
                    s.innerHTML = '[class*="cookie-banner"], [id*="cookie"], .fc-consent-root, .modal-backdrop { display: none !important; }';
                    document.documentElement.appendChild(s);
                })();
                """.trimIndent()
            ).append("\n")
        }

        for (ext in getCustomExtensions(context)) {
            if (ext.enabled && ext.script.isNotBlank()) {
                sb.append("try {\n").append(ext.script).append("\n} catch(e) {}\n")
            }
        }

        return sb.toString()
    }
}
