package com.fasthome.tv

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * Fast Home: a lightweight Apple-TV-style launcher.
 * The whole UI is built in code (no XML inflation) and laid out on a 1920x1080 design grid
 * that scales to the real screen width, so it looks the same on 1080p and 4K panels.
 */
class MainActivity : Activity(), TileHost {

    private var u = 1f
    private lateinit var glow: GlowView
    private lateinit var rows: LinearLayout
    private lateinit var rv1: RowView
    private lateinit var rv2: RowView
    private lateinit var ad1: TileAdapter
    private lateinit var ad2: TileAdapter
    private lateinit var prefs: SharedPreferences
    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private var firstShow = true
    private var resumed = false
    private var lastRow = 0
    private var lastAccent = 0
    private var sig = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dm = resources.displayMetrics
        u = (maxOf(dm.widthPixels, dm.heightPixels) / 1920f).coerceIn(0.5f, 3f)
        prefs = getSharedPreferences("usage", Context.MODE_PRIVATE)
        setContentView(buildUi())
        window.setBackgroundDrawable(null) // GlowView paints an opaque background: saves one full-screen overdraw
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            when (now) {
                is TileView -> rowFocus(now.row)
                is GearButton -> rowFocus(-1)
                else -> {}
            }
        }
    }

    override fun onStart() {
        super.onStart()
        loadApps() // cheap: the UI is only touched if the list of installed apps changed
    }

    override fun onResume() {
        super.onResume()
        resumed = true
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    // HOME pressed while already on the home screen -> back to the first tile.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (resumed) goHome()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        goHome()
    }

    // ---------------------------------------------------------------- UI

    private fun px(v: Float): Int = (v * u).toInt()

    private fun buildUi(): View {
        val root = FrameLayout(this)
        root.clipChildren = false

        glow = GlowView(this)
        root.addView(glow, FrameLayout.LayoutParams(MATCH, MATCH))

        // Clock, top left
        val time = TextClock(this)
        time.format12Hour = "h:mm"
        time.format24Hour = "HH:mm"
        time.setTextColor(Color.WHITE)
        time.setTextSize(TypedValue.COMPLEX_UNIT_PX, 108f * u)
        time.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        time.includeFontPadding = false

        val date = TextClock(this)
        date.format12Hour = "EEEE d MMMM"
        date.format24Hour = "EEEE d MMMM"
        date.setTextColor(0xB3FFFFFF.toInt())
        date.setTextSize(TypedValue.COMPLEX_UNIT_PX, 30f * u)
        date.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        val clock = LinearLayout(this)
        clock.orientation = LinearLayout.VERTICAL
        clock.addView(time)
        clock.addView(date)
        val clp = FrameLayout.LayoutParams(WRAP, WRAP)
        clp.leftMargin = px(96f)
        clp.topMargin = px(46f)
        root.addView(clock, clp)

        // Settings button, top right
        val gear = GearButton(this, u)
        gear.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                // no settings app
            }
        }
        val glp = FrameLayout.LayoutParams(px(76f), px(76f), Gravity.TOP or Gravity.END)
        glp.topMargin = px(58f)
        glp.rightMargin = px(96f)
        root.addView(gear, glp)

        // Two rows pinned to the bottom: TV apps (big banners) and other apps (smaller tiles)
        ad1 = TileAdapter(u, px(352f), px(198f), px(66f), px(34f), 0, this)
        ad2 = TileAdapter(u, px(256f), px(144f), px(60f), px(28f), 1, this)
        rv1 = makeRow(ad1, 26f, 24f)
        rv2 = makeRow(ad2, 22f, 20f)
        rv2.alpha = 0.5f

        rows = LinearLayout(this)
        rows.orientation = LinearLayout.VERTICAL
        rows.clipChildren = false
        rows.addView(rv1, LinearLayout.LayoutParams(MATCH, px(26f + 198f + 66f + 24f)))
        rows.addView(rv2, LinearLayout.LayoutParams(MATCH, px(22f + 144f + 60f + 20f)))
        val rlp = FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM)
        rlp.bottomMargin = px(28f)
        root.addView(rows, rlp)
        return root
    }

    private fun makeRow(ad: TileAdapter, top: Float, bottom: Float): RowView {
        val rv = RowView(this)
        rv.layoutManager = CenterLayoutManager(this)
        rv.adapter = ad
        rv.clipChildren = false
        rv.clipToPadding = false
        rv.setHasFixedSize(true)
        rv.itemAnimator = null
        rv.setItemViewCacheSize(8)
        rv.overScrollMode = View.OVER_SCROLL_NEVER
        rv.isFocusableInTouchMode = false
        rv.isFocusable = false
        rv.setPadding(px(96f), px(top), px(96f), px(bottom))
        return rv
    }

    /** The row that has focus stays bright, the other one dims (like tvOS). */
    private fun rowFocus(active: Int) {
        if (active == lastRow) return
        lastRow = active
        rv1.animate().alpha(if (active <= 0) 1f else 0.5f).setDuration(240L).start()
        rv2.animate().alpha(if (active == 1 || active < 0) 1f else 0.5f).setDuration(240L).start()
    }

    private fun goHome() {
        rv1.scrollToPosition(0)
        rv1.post {
            val h = rv1.findViewHolderForAdapterPosition(0)
            if (h != null) h.itemView.requestFocus() else rv1.requestFocus()
        }
    }

    // ---------------------------------------------------------------- Data

    private fun loadApps() {
        io.execute {
            try {
                val (lean, other) = queryApps()
                val s = (lean + other).map { it.key + it.label }.sorted().joinToString("|")
                ui.post {
                    if (s != sig) {
                        sig = s
                        showApps(lean, other)
                    }
                }
            } catch (t: Throwable) {
                // never crash the home screen
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun queryApps(): Pair<List<AppEntry>, List<AppEntry>> {
        val pm = packageManager
        val seen = HashSet<String>()
        val leanPkgs = HashSet<String>()
        val lean = ArrayList<AppEntry>()
        val other = ArrayList<AppEntry>()

        val tvIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        for (ri in pm.queryIntentActivities(tvIntent, 0)) {
            val ai = ri.activityInfo
            if (ai.packageName == packageName) continue
            if (!seen.add(ai.packageName + "/" + ai.name)) continue
            leanPkgs.add(ai.packageName)
            lean.add(entry(pm, ri, true))
        }
        val stdIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        for (ri in pm.queryIntentActivities(stdIntent, 0)) {
            val ai = ri.activityInfo
            if (ai.packageName == packageName || ai.packageName in leanPkgs) continue
            if (!seen.add(ai.packageName + "/" + ai.name)) continue
            other.add(entry(pm, ri, false))
        }
        // Most used first, then alphabetical.
        lean.sortWith(compareByDescending<AppEntry> { prefs.getInt(it.pkg, 0) }.thenBy { it.label.lowercase() })
        other.sortBy { it.label.lowercase() }
        return Pair(lean, other)
    }

    private fun entry(pm: PackageManager, ri: ResolveInfo, lean: Boolean): AppEntry {
        val ai = ri.activityInfo
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(if (lean) Intent.CATEGORY_LEANBACK_LAUNCHER else Intent.CATEGORY_LAUNCHER)
            .setClassName(ai.packageName, ai.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return AppEntry(
            ai.packageName + "/" + ai.name,
            ri.loadLabel(pm).toString(),
            ai.packageName,
            intent,
            ri,
            lean
        )
    }

    private fun showApps(lean: List<AppEntry>, other: List<AppEntry>) {
        ad1.items = lean
        ad1.notifyDataSetChanged()
        ad2.items = other
        ad2.notifyDataSetChanged()
        rv2.visibility = if (other.isEmpty()) View.GONE else View.VISIBLE

        if (firstShow) {
            firstShow = false
            // One entrance: the rows rise into place.
            rows.alpha = 0f
            rows.translationY = 70f * u
            rows.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(650L)
                .setInterpolator(DecelerateInterpolator(2f))
                .withLayer()
                .start()
            // Focus the first tile as soon as it exists.
            rv1.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(
                    v: View?, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, orr: Int, ob: Int
                ) {
                    val h = rv1.findViewHolderForAdapterPosition(0) ?: return
                    rv1.removeOnLayoutChangeListener(this)
                    rv1.post { h.itemView.requestFocus() }
                }
            })
        }
    }

    // ---------------------------------------------------------------- TileHost

    override fun onFocused(t: TileView) {
        val a = t.art ?: return
        if (a.accent != lastAccent) {
            lastAccent = a.accent
            glow.tint(a.accent)
        }
    }

    override fun onOpen(t: TileView) {
        val e = t.entry ?: return
        prefs.edit().putInt(e.pkg, prefs.getInt(e.pkg, 0) + 1).apply()
        try {
            val o = ActivityOptions.makeScaleUpAnimation(t.card, 0, 0, t.card.width, t.card.height)
            startActivity(e.intent, o.toBundle())
        } catch (ex: Exception) {
            Toast.makeText(this, "Can't open " + e.label, Toast.LENGTH_SHORT).show()
        }
    }

    // Long-press OK on a tile: app info (clear cache, uninstall...)
    override fun onMenu(t: TileView) {
        val e = t.entry ?: return
        try {
            val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + e.pkg))
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (ex: Exception) {
            // ignore
        }
    }
}
