package com.sree.habit

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import android.widget.Toast
import android.media.AudioManager
import android.view.KeyEvent

const val YT = "com.google.android.youtube"
const val IG = "com.instagram.android"

class Tracker : AccessibilityService() {
    private lateinit var store: Store
    private val handler = Handler(Looper.getMainLooper())
    private var lastApp = ""
    private var start = 0L
    private var startClock = ""
    private var lastUrl = ""
    private var lastSwipe = 0L
    private var lastKind: String? = null
    private var cover: TextView? = null
    private var lastShortSeen = 0L
    private var pill: TextView? = null
    private var lastBlock = 0L

    // Browser package -> address bar view id. Verify if a browser logs nothing.
    private val bars = mapOf(
        "com.android.chrome" to "com.android.chrome:id/url_bar",
        "com.brave.browser" to "com.brave.browser:id/url_bar",
        "com.microsoft.emmx" to "com.microsoft.emmx:id/url_bar",
        "com.sec.android.app.sbrowser" to "com.sec.android.app.sbrowser:id/location_bar_edit_text",
        "org.mozilla.firefox" to "org.mozilla.firefox:id/mozac_browser_toolbar_url_view"
    )

    private val tick = object : Runnable {
        override fun run() {
            check()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onServiceConnected() {
        store = Store(this)
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    private fun has(root: AccessibilityNodeInfo, id: String) =
        root.findAccessibilityNodeInfosByViewId(id).any { it.isVisibleToUser }

    // Fallback: any nearly full-height YouTube view whose id starts with reel_.
    // The height test skips the small Shorts shelf on the home page.
    private fun fullScreenReel(node: AccessibilityNodeInfo, depth: Int): Boolean {
        if (node.viewIdResourceName?.startsWith("$YT:id/reel_") == true && node.isVisibleToUser) {
            val box = Rect()
            node.getBoundsInScreen(box)
            if (box.height() > resources.displayMetrics.heightPixels * 0.7) return true
        }
        if (depth >= 25) return false
        return (0 until node.childCount).any { i ->
            node.getChild(i)?.let { fullScreenReel(it, depth + 1) } == true
        }
    }

    // These ids can change with app updates.
    private fun shortKind(root: AccessibilityNodeInfo, pkg: String) = when {
        pkg == YT && listOf("reel_recycler", "reel_player_page_container", "reel_watch_player")
            .any { has(root, "$YT:id/$it") } || fullScreenReel(root, 0) -> "Shorts"
        pkg == IG && listOf("clips_viewer_view_pager", "clips_viewer_container")
            .any { has(root, "$IG:id/$it") } -> "Reels"
        else -> null
    }

    private fun check() {
        if (!(getSystemService(POWER_SERVICE) as PowerManager).isInteractive) {
            hideCover()
            endSession()
            hidePill()
            return
        }
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString() ?: return
        if (pkg == "com.android.systemui") {
            hideCover()
            return
        }
        // Touching the cover can make it the active window for a moment.
        if (pkg.contains("inputmethod") || (pkg == packageName && cover != null)) return
        if (pkg != IG) hideCover()

        if (pkg != lastApp) {
            store.add("open", pkg)
            endSession()
            lastApp = pkg
            start = SystemClock.elapsedRealtime()
            startClock = java.time.LocalTime.now().withNano(0).toString()
        }
        store.add("time", pkg)

        var url = ""
        bars[pkg]?.let { id ->
            val bar = root.findAccessibilityNodeInfosByViewId(id).firstOrNull()
            if (bar != null && !bar.isFocused) url = bar.text?.toString().orEmpty()
        }
        if (url.isNotEmpty() && url != lastUrl) {
            lastUrl = url
            store.event("site $url")
        }

        var kind = shortKind(root, pkg)
        if (url.contains("youtube.com/shorts")) kind = "Shorts"
        if (url.contains("instagram.com/reel")) kind = "Reels"
        if (kind != null) {
            store.add("time", kind)
            val now = SystemClock.elapsedRealtime()
            // Count the first video on entering; swipes count the rest.
            if (now - lastShortSeen > 5000) {
                store.add("swipe", kind)
            }
            lastShortSeen = now
            lastKind = kind
            showPill(kind)
        } else hidePill()

        // Long video: YouTube player that is not a Short. Verify these ids on your phone.
        val long = kind == null && (url.contains("youtube.com/watch") ||
            (pkg == YT && (has(root, "$YT:id/watch_player") || has(root, "$YT:id/player_view"))))
        if (long) store.add("time", "Long")

        // Daily video cap for Shorts and Reels together. 0 = no cap.
        val cap = store.p.getInt("cap", 0)
        if (kind != null && cap > 0 &&
            store.today("swipe", "Shorts") + store.today("swipe", "Reels") > cap)
            block("Video cap", GLOBAL_ACTION_BACK)

        if (kind != null && over("short", "Shorts", "Reels")) block("Short videos", GLOBAL_ACTION_BACK)
        if (long && over("long", "Long")) stopLongVideo()
        // A like button under a post means the feed or a post is on screen, not messages.
        val feed = pkg == IG && (has(root, "$IG:id/row_feed_button_like") ||
            has(root, "$IG:id/row_feed_profile_header"))
        if (feed && over("ig", "Feed")) showCover(root)
        else {
            if (feed) store.add("time", "Feed")
            if (pkg == IG) hideCover()
        }
    }

    // Pause first: a paused video does not move into picture-in-picture.
    private fun stopLongVideo() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastBlock < 1500) return
        lastBlock = now
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
        handler.postDelayed({ performGlobalAction(GLOBAL_ACTION_HOME) }, 500)
        store.add("block", "Long videos")
        Toast.makeText(this, "Long videos blocked", Toast.LENGTH_SHORT).show()
    }

    // Covers only the posts, leaving the Stories row and navigation free.
    private fun showCover(root: AccessibilityNodeInfo) {
        fun bounds(id: String) = root.findAccessibilityNodeInfosByViewId(id)
            .firstOrNull { it.isVisibleToUser }?.let { Rect().apply(it::getBoundsInScreen) }
        val list = bounds("android:id/list") ?: return
        val top = bounds("$IG:id/reels_tray_container")?.bottom
            ?: bounds("$IG:id/row_feed_profile_header")?.top ?: list.top
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val params = WindowManager.LayoutParams(
            list.width(), maxOf(0, list.bottom - maxOf(top, list.top)),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE)
        params.gravity = Gravity.TOP or Gravity.LEFT
        params.x = list.left
        params.y = maxOf(top, list.top)
        val old = cover
        if (old != null) {
            wm.updateViewLayout(old, params)
            return
        }
        cover = TextView(this).also {
            it.text = "Feed hidden.\nStories and messages still work."
            it.gravity = Gravity.CENTER
            it.setTextColor(Color.WHITE)
            it.setBackgroundColor(Color.BLACK)
            it.isClickable = true
            wm.addView(it, params)
        }
        store.add("block", "Instagram feed")
    }

    private fun hideCover() {
        cover?.let { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) }
        cover = null
    }

    private fun showPill(kind: String) {
        val count = store.today("swipe", kind)
        val text = "$kind: $count"
        val old = pill
        if (old != null) {
            old.text = text
            return
        }
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density
        val paddingH = (16 * density).toInt()
        val paddingV = (8 * density).toInt()
        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#CC1F1A28"))
            cornerRadius = 20 * density
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (48 * density).toInt()
        }
        pill = TextView(this).also {
            it.text = text
            it.setTextColor(Color.WHITE)
            it.textSize = 14f
            it.background = bg
            it.setPadding(paddingH, paddingV, paddingH, paddingV)
            wm.addView(it, params)
        }
    }

    private fun hidePill() {
        pill?.let {
            try {
                (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it)
            } catch (e: Exception) { }
        }
        pill = null
    }

    private fun endSession() {
        if (lastApp.isEmpty()) return
        val secs = (SystemClock.elapsedRealtime() - start) / 1000
        store.event("app $lastApp from $startClock for $secs s")
        lastApp = ""
    }

    // Limit in minutes per day. 0 = always block.
    private fun over(type: String, vararg keys: String) =
        store.p.getBoolean("on_$type", false) &&
            keys.sumOf { store.today("time", it) } >= store.p.getInt("limit_$type", 0) * 60

    private fun block(name: String, action: Int) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastBlock < 1500) return
        lastBlock = now
        performGlobalAction(action)
        store.add("block", name)
        Toast.makeText(this, "$name blocked", Toast.LENGTH_SHORT).show()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (!::store.isInitialized) return
        if (event.eventType != AccessibilityEvent.TYPE_VIEW_SCROLLED) return
        val pkg = event.packageName?.toString()
        val now = SystemClock.elapsedRealtime()
        // The once-a-second check has already recognised the short-video screen.
        val kind = lastKind ?: return
        if (now - lastShortSeen > 3000) return
        if (pkg != lastApp) return
        // Sideways-only scrolls are not a swipe to the next video.
        if (android.os.Build.VERSION.SDK_INT >= 28 && event.scrollDeltaY == 0) return
        // Ignore small scrolling areas such as comments.
        event.source?.let {
            val box = Rect()
            it.getBoundsInScreen(box)
            if (box.height() < resources.displayMetrics.heightPixels / 2) return
        }
        // One swipe sends a burst of events, so a quiet gap starts a new one.
        val isNew = now - lastSwipe > 700
        lastSwipe = now
        if (isNew) {
            store.add("swipe", kind)
            showPill(kind)
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        hideCover()
        handler.removeCallbacks(tick)
        if (::store.isInitialized) endSession()
        hidePill()
        super.onDestroy()
    }
}
