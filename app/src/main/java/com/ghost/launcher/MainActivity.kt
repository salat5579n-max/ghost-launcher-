package com.ghost.launcher

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import kotlin.math.abs

data class AppInfo(val label: String, val pkg: String, val cls: String?, val icon: Drawable)

class MainActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var wall: ImageView
    private lateinit var scrim: View
    private lateinit var home: HomeLayer
    private lateinit var drawer: LinearLayout
    private lateinit var grid: GridView
    private lateinit var search: EditText
    private lateinit var dock: LinearLayout
    private lateinit var ghost: ImageView
    private lateinit var hint: ImageView

    private val apps = ArrayList<AppInfo>()
    private val shown = ArrayList<AppInfo>()
    private val adapter = AppAdapter()
    private var progress = 0f
    private var drawerAnim: ValueAnimator? = null
    private var wallIndex = 0
    private val easeOut = PathInterpolator(0.2f, 0f, 0f, 1f)
    private val gray = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
    private var insetTop = 0
    private var insetBottom = 0
    private val floaters = ArrayList<ValueAnimator>()

    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { loadApps() }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun mono(style: Int = Typeface.NORMAL) = Typeface.create(Typeface.MONOSPACE, style)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }

        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        wall = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        scrim = View(this).apply { setBackgroundColor(Color.BLACK); alpha = 0f }
        home = HomeLayer(this)
        buildHome()
        buildDrawer()

        val mp = ViewGroup.LayoutParams.MATCH_PARENT
        root.addView(wall, FrameLayout.LayoutParams(mp, mp))
        root.addView(home, FrameLayout.LayoutParams(mp, mp))
        root.addView(scrim, FrameLayout.LayoutParams(mp, mp))
        root.addView(drawer, FrameLayout.LayoutParams(mp, mp))
        setContentView(root)

        root.setOnApplyWindowInsetsListener { _, ins ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = ins.getInsets(WindowInsets.Type.systemBars())
                insetTop = b.top; insetBottom = b.bottom
            } else {
                @Suppress("DEPRECATION")
                run { insetTop = ins.systemWindowInsetTop; insetBottom = ins.systemWindowInsetBottom }
            }
            home.setPadding(0, insetTop, 0, insetBottom)
            drawer.setPadding(dp(16), insetTop + dp(12), dp(16), insetBottom)
            ins
        }

        applyWallpaper(false)
        setProgress(0f)
        loadApps()
        registerPackageReceiver()
        startFloaters()
        // intro: ghost + clock fade in
        home.alpha = 0f
        home.animate().alpha(1f).setDuration(700).setInterpolator(easeOut).start()
    }

    override fun onDestroy() {
        super.onDestroy()
        try { unregisterReceiver(pkgReceiver) } catch (_: Exception) {}
        floaters.forEach { it.cancel() }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.action == Intent.ACTION_MAIN) animateDrawer(0f)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (progress > 0f) animateDrawer(0f)
    }

    // ---------------------------------------------------------------- home

    private fun buildHome() {
        val clock = TextClock(this).apply {
            format12Hour = "h:mm"; format24Hour = "HH:mm"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 84f)
            typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
            includeFontPadding = false
            gravity = Gravity.CENTER
        }
        val date = TextClock(this).apply {
            format12Hour = "EEE d MMM"; format24Hour = "EEE d MMM"
            setTextColor(0xB3FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = mono()
            letterSpacing = 0.2f
            setAllCaps(true)
            gravity = Gravity.CENTER
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(clock, LinearLayout.LayoutParams(-2, -2))
            addView(date, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        }
        home.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = dp(72) })

        ghost = ImageView(this).apply {
            setImageDrawable(pixel(R.drawable.ic_ghost))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        home.addView(ghost, FrameLayout.LayoutParams(dp(110), dp(120), Gravity.CENTER).apply { topMargin = dp(20) })

        hint = ImageView(this).apply {
            setImageResource(R.drawable.ic_ak)
            scaleType = ImageView.ScaleType.FIT_CENTER
            alpha = 0.6f
        }
        home.addView(hint, FrameLayout.LayoutParams(dp(44), dp(40), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(124) })

        dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        home.addView(dock, FrameLayout.LayoutParams(-1, dp(84), Gravity.BOTTOM).apply { bottomMargin = dp(24) })
    }

    private fun pixel(res: Int): Drawable {
        val d = BitmapDrawable(resources, android.graphics.BitmapFactory.decodeResource(resources, res))
        d.setFilterBitmap(false)
        return d
    }

    private fun startFloaters() {
        floaters += ObjectAnimator.ofFloat(ghost, View.TRANSLATION_Y, 0f, -dp(10).toFloat()).apply {
            duration = 1800; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator(); start()
        }
        floaters += ObjectAnimator.ofFloat(hint, View.ALPHA, 0.25f, 0.9f).apply {
            duration = 1400; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator(); start()
        }
        floaters += ObjectAnimator.ofFloat(hint, View.TRANSLATION_Y, 0f, -dp(6).toFloat()).apply {
            duration = 1400; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator(); start()
        }
    }

    private fun fillDock() {
        dock.removeAllViews()
        val intents = listOf(
            Intent(Intent.ACTION_DIAL),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")),
            Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        )
        val pm = packageManager
        val used = HashSet<String>()
        for (i in intents) {
            val ri = pm.queryIntentActivities(i, PackageManager.MATCH_DEFAULT_ONLY).firstOrNull() ?: continue
            val pkg = ri.activityInfo.packageName
            if (pkg == "android" || !used.add(pkg)) continue
            val li = pm.getLaunchIntentForPackage(pkg) ?: continue
            val app = AppInfo(ri.loadLabel(pm).toString(), pkg, li.component?.className, ri.loadIcon(pm))
            val t = tile(app, false)
            dock.addView(t, LinearLayout.LayoutParams(0, -1, 1f))
        }
    }

    // -------------------------------------------------------------- wallpaper

    private val wallRes = intArrayOf(R.drawable.wp_topo, R.drawable.wp_zigzag, 0)

    private fun wallDrawable(i: Int): Drawable =
        if (wallRes[i] == 0) ColorDrawable(Color.BLACK)
        else BitmapDrawable(resources, android.graphics.BitmapFactory.decodeResource(resources, wallRes[i]))

    private fun applyWallpaper(animate: Boolean) {
        wallIndex = getSharedPreferences("ghost", MODE_PRIVATE).getInt("wall", 0).coerceIn(0, wallRes.size - 1)
        wall.setImageDrawable(wallDrawable(wallIndex))
    }

    fun cycleWallpaper() {
        wallIndex = (wallIndex + 1) % wallRes.size
        getSharedPreferences("ghost", MODE_PRIVATE).edit().putInt("wall", wallIndex).apply()
        wall.animate().alpha(0f).setDuration(220).withEndAction {
            wall.setImageDrawable(wallDrawable(wallIndex))
            wall.animate().alpha(1f).setDuration(380).setInterpolator(DecelerateInterpolator()).start()
        }.start()
    }

    // ----------------------------------------------------------------- drawer

    private fun buildDrawer() {
        drawer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }

        val handle = View(this).apply { setBackgroundColor(0x66FFFFFF) }
        val handleBox = FrameLayout(this)
        handleBox.addView(handle, FrameLayout.LayoutParams(dp(40), dp(4), Gravity.CENTER))

        search = EditText(this).apply {
            hint = "search"
            setHintTextColor(0x66FFFFFF)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = mono()
            background = null
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
            setPadding(dp(4), dp(12), dp(4), dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { filter(s?.toString().orEmpty()) }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
            setOnEditorActionListener { _, _, _ ->
                shown.firstOrNull()?.let { launch(it, this) }
                true
            }
        }
        val line = View(this).apply { setBackgroundColor(0x33FFFFFF) }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(handleBox, LinearLayout.LayoutParams(-1, dp(24)))
            addView(search, LinearLayout.LayoutParams(-1, -2))
            addView(line, LinearLayout.LayoutParams(-1, dp(1)))
        }
        // swipe down on header closes the drawer, following the finger
        header.setOnTouchListener(object : View.OnTouchListener {
            var startY = 0f; var moved = false; var vt: VelocityTracker? = null
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                if (e.action == MotionEvent.ACTION_DOWN) { startY = e.rawY; moved = false; vt?.recycle(); vt = VelocityTracker.obtain() }
                vt?.addMovement(e)
                when (e.actionMasked) {
                    MotionEvent.ACTION_MOVE -> {
                        val dy = e.rawY - startY
                        if (dy > ViewConfiguration.get(v.context).scaledTouchSlop) moved = true
                        if (moved) { hideKeyboard(); setProgress((1f - dy / (root.height * 0.7f)).coerceIn(0f, 1f)) }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (moved) {
                            vt?.computeCurrentVelocity(1000)
                            val vy = vt?.yVelocity ?: 0f
                            animateDrawer(if (vy > 800f || (progress < 0.6f && vy > -800f)) 0f else 1f)
                        }
                        vt?.recycle(); vt = null
                    }
                }
                return moved || e.action == MotionEvent.ACTION_DOWN
            }
        })

        grid = GridView(this).apply {
            numColumns = 4
            verticalSpacing = dp(18)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            selector = ColorDrawable(Color.TRANSPARENT)
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            setPadding(0, dp(18), 0, dp(24))
            adapter = this@MainActivity.adapter
        }
        drawer.addView(header, LinearLayout.LayoutParams(-1, -2))
        drawer.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun hideKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(search.windowToken, 0)
    }

    fun setProgress(p: Float) {
        progress = p
        drawer.visibility = if (p <= 0f) View.GONE else View.VISIBLE
        drawer.translationY = (1f - p) * root.height
        drawer.alpha = (p * 2f).coerceAtMost(1f)
        scrim.alpha = p * 0.85f
        home.alpha = 1f - p * 0.95f
        val hs = 1f - 0.06f * p
        home.scaleX = hs; home.scaleY = hs
        val ws = 1f + 0.08f * p
        wall.scaleX = ws; wall.scaleY = ws
    }

    fun animateDrawer(target: Float) {
        drawerAnim?.cancel()
        val wasClosed = progress <= 0.02f
        drawerAnim = ValueAnimator.ofFloat(progress, target).apply {
            duration = (120 + 340 * abs(target - progress)).toLong().coerceAtLeast(180)
            interpolator = easeOut
            addUpdateListener { setProgress(it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (target == 0f) {
                        hideKeyboard(); search.setText(""); search.clearFocus(); grid.setSelection(0)
                    }
                }
            })
            start()
        }
        if (target == 1f && wasClosed) {
            drawer.visibility = View.VISIBLE
            grid.post { staggerTiles() }
        }
    }

    private fun staggerTiles() {
        for (i in 0 until grid.childCount) {
            val c = grid.getChildAt(i)
            c.alpha = 0f
            c.translationY = dp(36).toFloat()
            c.animate().alpha(1f).translationY(0f)
                .setStartDelay(60L + i * 16L).setDuration(340)
                .setInterpolator(easeOut).start()
        }
    }

    // ------------------------------------------------------------------- apps

    private fun loadApps() {
        Thread {
            val pm = packageManager
            val list = pm.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
            ).mapNotNull {
                if (it.activityInfo.packageName == packageName) null
                else AppInfo(it.loadLabel(pm).toString(), it.activityInfo.packageName, it.activityInfo.name, it.loadIcon(pm))
            }.sortedBy { it.label.lowercase() }
            runOnUiThread {
                apps.clear(); apps.addAll(list)
                filter(search.text?.toString().orEmpty())
                fillDock()
            }
        }.start()
    }

    private fun filter(q: String) {
        shown.clear()
        val s = q.trim().lowercase()
        shown.addAll(if (s.isEmpty()) apps else apps.filter { it.label.lowercase().contains(s) })
        adapter.notifyDataSetChanged()
    }

    private fun registerPackageReceiver() {
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(pkgReceiver, f, Context.RECEIVER_EXPORTED)
        else registerReceiver(pkgReceiver, f)
    }

    private fun launch(app: AppInfo, from: View) {
        try {
            val i = if (app.cls != null)
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(app.pkg, app.cls)
            else packageManager.getLaunchIntentForPackage(app.pkg) ?: return
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            val o = ActivityOptions.makeScaleUpAnimation(from, 0, 0, from.width, from.height)
            startActivity(i, o.toBundle())
        } catch (_: Exception) {}
    }

    private fun appInfoScreen(app: AppInfo) {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.pkg}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {}
    }

    private fun tile(app: AppInfo, label: Boolean): View {
        val icon = ImageView(this).apply {
            setImageDrawable(app.icon.constantState?.newDrawable()?.mutate() ?: app.icon)
            colorFilter = gray
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val tv = TextView(this).apply {
            text = if (label) app.label else ""
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = mono(); gravity = Gravity.CENTER
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(icon, LinearLayout.LayoutParams(dp(52), dp(52)))
            if (label) addView(tv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            bind(this, app)
        }
    }

    private fun bind(v: View, app: AppInfo) {
        v.setOnClickListener { launch(app, v) }
        v.setOnLongClickListener { appInfoScreen(app); true }
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> view.animate().scaleX(0.86f).scaleY(0.86f).setDuration(120).setInterpolator(DecelerateInterpolator()).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(OvershootInterpolator(3f)).start()
            }
            false
        }
    }

    inner class AppAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(p: Int) = shown[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, convert: View?, parent: ViewGroup?): View {
            val app = shown[p]
            val v = (convert as? LinearLayout) ?: tile(app, true) as LinearLayout
            if (convert != null) {
                (v.getChildAt(0) as ImageView).apply {
                    setImageDrawable(app.icon.constantState?.newDrawable()?.mutate() ?: app.icon)
                    colorFilter = gray
                }
                (v.getChildAt(1) as TextView).text = app.label
                bind(v, app)
            }
            return v
        }
    }

    // ------------------------------------------------------------ home gestures

    inner class HomeLayer(c: Context) : FrameLayout(c) {
        private val slop = ViewConfiguration.get(c).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var dragging = false
        private var vt: VelocityTracker? = null
        private val longPress = Runnable { if (!dragging) { performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); cycleWallpaper() } }

        private fun start(e: MotionEvent, withLongPress: Boolean) {
            downX = e.rawX; downY = e.rawY; dragging = false
            vt?.recycle(); vt = VelocityTracker.obtain(); vt?.addMovement(e)
            drawerAnim?.cancel()
            removeCallbacks(longPress)
            if (withLongPress) postDelayed(longPress, 600)
        }

        private fun isUpSwipe(e: MotionEvent) =
            (downY - e.rawY) > slop && (downY - e.rawY) > abs(downX - e.rawX)

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> start(e, false)
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(e)
                    if (!dragging && isUpSwipe(e)) { dragging = true; removeCallbacks(longPress); return true }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(longPress)
            }
            return false
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            vt?.addMovement(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { start(e, true); return true }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && isUpSwipe(e)) { dragging = true; removeCallbacks(longPress) }
                    if (dragging) {
                        if (drawer.visibility != View.VISIBLE) { drawer.visibility = View.VISIBLE; grid.post { staggerTiles() } }
                        setProgress(((downY - e.rawY) / (root.height * 0.7f)).coerceIn(0f, 1f))
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPress)
                    if (dragging) {
                        vt?.computeCurrentVelocity(1000)
                        val vy = vt?.yVelocity ?: 0f
                        animateDrawer(if (vy < -800f || (progress > 0.35f && vy < 800f)) 1f else 0f)
                    }
                    vt?.recycle(); vt = null
                }
            }
            return true
        }
    }
}
