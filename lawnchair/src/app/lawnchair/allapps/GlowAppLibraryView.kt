/*
 * Copyright 2026 Glow Launcher contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.lawnchair.allapps

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.doOnLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.lawnchair.flowerpot.Flowerpot
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import app.lawnchair.views.GlowGlass
import com.android.launcher3.BubbleTextView
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Predicate
import kotlin.math.roundToInt

/**
 * Glow "App Library" (iOS style): the app drawer shows automatic categories as glass tiles.
 * Each tile shows three apps that open with one tap plus a mini grid that opens the whole
 * category, like a folder. Search stays on top; "A–Z" switches to an alphabetical list.
 *
 * Everything scrollable is a [RecyclerView], so only the rows on screen exist as views.
 * Categories are computed off the main and model threads, cached per package and
 * rebuilt at most once per burst of app changes.
 */
class GlowAppLibraryView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    private data class Category(val key: String, val label: String, val apps: List<AppInfo>)

    private val launcher: Launcher = Launcher.getLauncher(context)
    private val density = resources.displayMetrics.density

    private val tilesAdapter = TilesAdapter()
    private val tilesLayout = GridLayoutManager(context, 2).apply {
        spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int = if (position == 0) spanCount else 1
        }
    }
    private val tiles = RecyclerView(context).apply {
        layoutManager = tilesLayout
        adapter = tilesAdapter
        itemAnimator = null
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        // iOS-like glide and elastic ends
        app.lawnchair.views.GlowScroll.apply(this)
        // No built-in fading edge: with clipToPadding=false it fades at the padding line and
        // leaves a hard band below it. The library masks the true edges itself (drawChild).
        isVerticalFadingEdgeEnabled = false
    }

    private val edgeMask = android.graphics.Paint().apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT)
    }
    private var topMask: android.graphics.Shader? = null
    private var bottomMask: android.graphics.Shader? = null
    private var maskSize = 0

    private fun topFade() = dp(TOP_FADE_DP)
    private fun bottomFade() = bottomInset + dp(BOTTOM_FADE_DP)

    /** Fades the tiles out softly under the search bar and above the gesture bar. */
    override fun drawChild(canvas: android.graphics.Canvas, child: View, drawingTime: Long): Boolean {
        if (child !== tiles || width == 0 || height == 0) return super.drawChild(canvas, child, drawingTime)
        val h = height.toFloat()
        val size = height * 31 + bottomFade()
        if (size != maskSize) {
            maskSize = size
            topMask = android.graphics.LinearGradient(
                0f, 0f, 0f, topFade().toFloat(),
                Color.BLACK, Color.TRANSPARENT, android.graphics.Shader.TileMode.CLAMP,
            )
            bottomMask = android.graphics.LinearGradient(
                0f, h - bottomFade(), 0f, h,
                intArrayOf(Color.TRANSPARENT, 0x99000000.toInt(), Color.BLACK),
                floatArrayOf(0f, 0.55f, 1f),
                android.graphics.Shader.TileMode.CLAMP,
            )
        }
        val save = canvas.saveLayer(0f, 0f, width.toFloat(), h, null)
        val result = super.drawChild(canvas, child, drawingTime)
        if (tiles.canScrollVertically(-1)) {
            edgeMask.shader = topMask
            canvas.drawRect(0f, 0f, width.toFloat(), topFade().toFloat(), edgeMask)
        }
        edgeMask.shader = bottomMask
        canvas.drawRect(0f, h - bottomFade(), width.toFloat(), h, edgeMask)
        canvas.restoreToCount(save)
        return result
    }

    private var folderOverlay: View? = null
    private var categories: List<Category> = emptyList()
    private var generation = 0
    private var bottomInset = 0

    /** Supplies the apps to show (personal and work profile, hidden apps removed). */
    var appsProvider: (() -> List<AppInfo>)? = null

    /** Switches to the classic list, which holds the locked Private Space section. */
    var onShowAllApps: (() -> Unit)? = null

    /** True when a Private Space is set up; the A–Z list then links to it. */
    var hasPrivateSpace: (() -> Boolean)? = null

    private val rebuildRunnable = Runnable { doRebuild() }

    init {
        addView(tiles, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        setBottomInset(0)
        liveViews.add(this)
    }

    fun setBottomInset(bottom: Int) {
        bottomInset = bottom
        val side = dp(SIDE_PADDING_DP)
        tiles.setPadding(side, dp(10), side, bottom + dp(BOTTOM_FADE_DP) + dp(8))
        maskSize = 0
        invalidate()
        listView?.setPadding(0, 0, 0, bottom + dp(24))
    }

    fun canScrollUp(): Boolean = folderOverlay != null ||
        (listView?.canScrollVertically(-1) ?: tiles.canScrollVertically(-1))

    fun scrollToTop() {
        tiles.scrollToPosition(0)
        listView?.scrollToPosition(0)
    }

    /** Schedules a rebuild; bursts of app updates (installs, icon changes) collapse into one. */
    fun rebuild() {
        removeCallbacks(rebuildRunnable)
        if (categories.isEmpty()) post(rebuildRunnable) else postDelayed(rebuildRunnable, REBUILD_DELAY_MS)
    }

    private fun doRebuild() {
        val apps = appsProvider?.invoke() ?: return
        val gen = ++generation
        val appContext = context.applicationContext
        // Flowerpot's manager must be obtained on the main thread
        val pots = runCatching { Flowerpot.Manager.getInstance(appContext).getAllPots().toList() }
            .getOrDefault(emptyList())
        UI_HELPER_EXECUTOR.execute {
            val result = runCatching { categorize(appContext, apps, pots) }.getOrDefault(emptyList())
            MAIN_EXECUTOR.execute {
                if (gen != generation) return@execute
                categories = result
                tilesAdapter.notifyDataSetChanged()
                refreshOpenList()
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == oldw) return
        val cols = GlowCategoryRules.tileColumns(w / density)
        if (cols != tilesLayout.spanCount) tilesLayout.spanCount = cols
        post { tilesAdapter.notifyDataSetChanged() }
    }

    private fun tileSize(): Int {
        val inner = width - tiles.paddingLeft - tiles.paddingRight
        val cols = tilesLayout.spanCount
        return ((inner - dp(TILE_GAP_DP) * (cols - 1)) / cols).coerceAtLeast(0)
    }

    // ---------------------------------------------------------------------------------------
    // Tiles
    // ---------------------------------------------------------------------------------------

    private class Holder(val root: FrameLayout) : RecyclerView.ViewHolder(root)

    private inner class TilesAdapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount(): Int = if (categories.isEmpty()) 0 else categories.size + 1
        override fun getItemViewType(position: Int): Int = if (position == 0) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(FrameLayout(context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT,
                )
            })

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val root = holder.root
            root.removeAllViews()
            if (position == 0) {
                // "A–Z" pill to switch to the alphabetical list
                root.addView(
                    GlowGlass.pill(context, context.getString(R.string.glow_library_all_apps), PILL_HEIGHT_DP).apply {
                        contentDescription = context.getString(R.string.glow_library_all_apps_description)
                        setOnClickListener { openList() }
                    },
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END),
                )
                root.setPadding(0, 0, 0, dp(4))
                return
            }
            val index = position - 1
            val size = tileSize()
            if (size <= 0 || index >= categories.size) return
            val cols = tilesLayout.spanCount
            val column = index % cols
            val gap = dp(TILE_GAP_DP)
            // Distribute the gap so every tile keeps the same size
            root.setPadding(gap * column / cols, 0, gap - gap * (column + 1) / cols, dp(14))
            root.addView(
                createTile(categories[index], size),
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL),
            )
        }
    }

    /**
     * Geometry of a tile: four equal slots with the same spacing between the slots as
     * around them, so big icons and the mini grid line up on one grid.
     */
    private class TileGeometry(tileSize: Int, density: Float) {
        val space = (tileSize * TILE_SPACE_RATIO).roundToInt().coerceAtLeast((8 * density).roundToInt())
        val slot = ((tileSize - 3 * space) / 2).coerceAtLeast(1)
        // Spread any rounding leftover evenly on both sides
        val pad = (tileSize - 2 * slot - space) / 2
        val radius = tileSize * TILE_RADIUS_RATIO

        fun left(index: Int) = pad + (index % 2) * (slot + space)
        fun top(index: Int) = pad + (index / 2) * (slot + space)
    }

    private fun createTile(category: Category, tileSize: Int): View {
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val geo = TileGeometry(tileSize, density)
        val square = FrameLayout(context).apply {
            background = GlowGlass.drawable(context, geo.radius, GlowGlass.Level.TILE)
            clipChildren = false
            clipToPadding = false
        }
        // Big icons are the apps used most; "Recently added" keeps its newest-first order
        val apps = if (category.key == "recent") category.apps else GlowLaunchStats.ranked(context, category.apps)
        val bigCount = if (apps.size <= 4) apps.size else 3
        for (i in 0 until bigCount) {
            addBigIcon(square, apps[i], geo, i)
        }
        if (apps.size > 4) {
            val rest = apps.size - 3
            square.addView(
                createMiniGrid(apps.subList(3, minOf(7, apps.size)), geo.slot, category.label, rest) {
                    openCategory(category, square)
                },
                LayoutParams(geo.slot, geo.slot).apply {
                    leftMargin = geo.left(3)
                    topMargin = geo.top(3)
                },
            )
        }
        column.addView(square, LinearLayout.LayoutParams(tileSize, tileSize))
        column.addView(TextView(context).apply {
            text = category.label
            setTextColor(GlowGlass.ON_GLASS)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, GlowGlass.Type.LABEL)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.01f
            includeFontPadding = false
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), 0x66000000)
            // 44dp tall so the name is a comfortable target (it was 30dp); the text stays
            // centred, close to the tile
            minHeight = dp(GlowGlass.MIN_TOUCH_DP - 4)
            setOnClickListener { openCategory(category, square) }
            contentDescription = context.getString(R.string.glow_library_open_named, category.label, apps.size)
            GlowGlass.asHeading(this)
            GlowGlass.asButton(this)
        }, LinearLayout.LayoutParams(tileSize, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(0)
        })
        return column
    }

    private fun bubble(app: AppInfo, parent: ViewGroup): BubbleTextView {
        val icon = LayoutInflater.from(context)
            .inflate(R.layout.all_apps_icon, parent, false) as BubbleTextView
        icon.applyFromApplicationInfo(app)
        icon.setOnClickListener(launcher.itemOnClickListener)
        icon.setOnLongClickListener(launcher.allAppsItemLongClickListener)
        icon.setLongPressTimeoutFactor(1f)
        return icon
    }

    /**
     * A big icon that fills its slot exactly. BubbleTextView draws its icon at a fixed size
     * (with room for a label), so the view is made exactly icon-sized, the hidden label gets
     * no space, and the view is scaled to the slot around its centre.
     */
    private fun addBigIcon(square: FrameLayout, app: AppInfo, geo: TileGeometry, index: Int) {
        val view = bubble(app, square)
        view.setTextVisibility(false)
        view.setCenterVertically(false)
        view.compoundDrawablePadding = 0
        view.setPadding(0, 0, 0, 0)
        val icon = view.iconSize.takeIf { it > 0 } ?: geo.slot
        val scale = geo.slot.toFloat() / icon
        view.pivotX = icon / 2f
        view.pivotY = icon / 2f
        view.scaleX = scale
        view.scaleY = scale
        // The label is hidden, so TalkBack needs the name explicitly
        view.contentDescription = app.contentDescription ?: app.title
        val offset = (geo.slot - icon) / 2
        square.addView(view, LayoutParams(icon, icon).apply {
            leftMargin = geo.left(index) + offset
            topMargin = geo.top(index) + offset
        })
    }

    private fun createMiniGrid(
        apps: List<AppInfo>,
        slot: Int,
        label: String,
        count: Int,
        onClick: () -> Unit,
    ): View {
        val grid = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            contentDescription = context.getString(R.string.glow_library_more_apps, label, count)
            GlowGlass.asButton(this)
        }
        // Same proportions as the tile itself, one level smaller
        val gap = (slot * MINI_GAP_RATIO).roundToInt().coerceAtLeast(dp(3))
        val mini = (slot - gap) / 2
        val start = (slot - 2 * mini - gap) / 2
        // One row (5 or 6 apps in the category) sits in the middle of the slot, level with
        // the big icon next to it, instead of hanging at the top
        val rows = (apps.size + 1) / 2
        val top = (slot - rows * mini - (rows - 1) * gap) / 2
        apps.forEachIndexed { i, app ->
            grid.addView(ImageView(context).apply {
                setImageDrawable(app.newIcon(context))
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(mini, mini).apply {
                leftMargin = start + (i % 2) * (mini + gap)
                topMargin = top + (i / 2) * (mini + gap)
            })
        }
        return grid
    }

    // ---------------------------------------------------------------------------------------
    // Opened category (like a folder)
    // ---------------------------------------------------------------------------------------

    private fun openCategory(category: Category, from: View?) {
        closeCategory(animate = false)
        val canBlur = GlowGlass.canAffordBlur(context)
        val animate = GlowGlass.animationsEnabled()
        val overlay = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(if (canBlur) 70 else 170, 0, 0, 0))
            isClickable = true
            setOnClickListener { closeCategory() }
            contentDescription = context.getString(R.string.glow_close)
            alpha = if (animate) 0f else 1f
        }
        // Frosted backdrop: the library behind the open category blurs in with the dim
        overlay.animate().setUpdateListener { setTilesBlur(if (canBlur) overlay.alpha else 0f) }
        if (!animate) setTilesBlur(if (canBlur) 1f else 0f)
        // iOS folder size: about 80% of the screen width, not edge to edge
        val cardWidth = (width * CATEGORY_WIDTH_FRACTION).toInt().coerceAtMost(width - 2 * dp(20))
        val cardPad = dp(16)
        // iOS: an open category is a 3x3 grid like a folder; more apps on further pages
        val columns = CATEGORY_GRID
        val cellWidth = (cardWidth - 2 * cardPad) / columns
        val cellHeight = launcher.deviceProfile.allAppsProfile.cellHeightPx

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GlowGlass.drawable(context, dp(36).toFloat(), GlowGlass.Level.CARD)
            setPadding(cardPad, cardPad, cardPad, cardPad)
            isClickable = true
        }
        card.addView(TextView(context).apply {
            text = category.label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, GlowGlass.Type.SHEET_TITLE)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(4), 0, 0, dp(12))
            GlowGlass.asHeading(this)
        })
        val apps = category.apps
        // iOS folder: 3x3 pages that swipe sideways, with page dots under them
        val pages = apps.chunked(CATEGORY_GRID * CATEGORY_GRID)
        val pageWidth = cardWidth - 2 * cardPad
        val rows = CATEGORY_GRID
        val pageHeight = rows * cellHeight
        val dots = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = if (pages.size > 1) VISIBLE else GONE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            repeat(pages.size) { i ->
                addView(View(context).apply {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(Color.WHITE)
                    }
                    alpha = if (i == 0) 1f else 0.35f
                }, LinearLayout.LayoutParams(dp(7), dp(7)).apply {
                    marginStart = dp(4)
                    marginEnd = dp(4)
                })
            }
        }
        val pagerLayout = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        val grid = RecyclerView(context).apply {
            layoutManager = pagerLayout
            itemAnimator = null
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount() = pages.size
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                    object : RecyclerView.ViewHolder(FrameLayout(context).apply {
                        layoutParams = RecyclerView.LayoutParams(pageWidth, pageHeight)
                    }) {}

                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                    val page = holder.itemView as FrameLayout
                    page.removeAllViews()
                    pages[position].forEachIndexed { i, app ->
                        page.addView(bubble(app, page), LayoutParams(cellWidth, cellHeight).apply {
                            leftMargin = (i % columns) * cellWidth
                            topMargin = (i / columns) * cellHeight
                        })
                    }
                }
            }
            androidx.recyclerview.widget.PagerSnapHelper().attachToRecyclerView(this)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (pages.size < 2 || pageWidth <= 0) return
                    // The dot follows the page under the middle of the card
                    val offset = recyclerView.computeHorizontalScrollOffset()
                    val current = ((offset + pageWidth / 2) / pageWidth).coerceIn(0, pages.size - 1)
                    for (d in 0 until dots.childCount) {
                        val target = if (d == current) 1f else 0.35f
                        val dot = dots.getChildAt(d)
                        if (dot.alpha != target) {
                            dot.animate().alpha(target).setDuration(GlowGlass.Motion.SHORT)
                                .setInterpolator(GlowGlass.Motion.STANDARD).start()
                        }
                    }
                }
            })
        }
        card.addView(grid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, pageHeight))
        card.addView(dots, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(20)).apply {
            topMargin = dp(6)
        })
        overlay.addView(card, LayoutParams(cardWidth, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        folderOverlay = overlay
        folderCard = card
        folderOrigin = from?.let { java.lang.ref.WeakReference(it) }
        if (animate) {
            overlay.animate().alpha(1f).setDuration(GlowGlass.Motion.MEDIUM)
                .setInterpolator(GlowGlass.Motion.STANDARD).start()
            // Like a folder: the card grows out of the tile that was tapped
            card.alpha = 0f
            card.doOnLayout {
                if (!placeOnOrigin(card, from)) {
                    card.scaleX = 0.9f
                    card.scaleY = 0.9f
                }
                card.animate().alpha(1f).setDuration(GlowGlass.Motion.SHORT)
                    .setInterpolator(GlowGlass.Motion.STANDARD).start()
                card.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(GlowGlass.Motion.LONG)
                    .setInterpolator(GlowGlass.Motion.ENTER)
                    .start()
            }
        }
        card.post { card.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED) }
    }

    // ---------------------------------------------------------------------------------------
    // Alphabetical list (the "A–Z" pill), with an index strip on the right
    // ---------------------------------------------------------------------------------------

    private sealed class Row {
        data class Header(val letter: String) : Row()
        data class App(val app: AppInfo, val divider: Boolean) : Row()
        data object PrivateSpace : Row()
    }

    private var listOverlay: View? = null
    private var listView: RecyclerView? = null

    /** Rebuilds an open A-Z list in place (an app was installed, removed or renamed). */
    private fun refreshOpenList() {
        val list = listView ?: return
        val lm = list.layoutManager as? LinearLayoutManager ?: return
        val first = lm.findFirstVisibleItemPosition()
        val offset = lm.findViewByPosition(first)?.top ?: 0
        closeList(animate = false)
        openList(animateIn = false)
        if (first > 0) (listView?.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(first, offset)
    }

    private fun openList(animateIn: Boolean = true) {
        if (listOverlay != null) return
        val apps = appsProvider?.invoke() ?: return
        val collator = java.text.Collator.getInstance(Locale.getDefault())
        val sorted = apps.sortedWith { a, b -> collator.compare(a.title?.toString() ?: "", b.title?.toString() ?: "") }

        val rows = ArrayList<Row>(sorted.size + 30)
        val sections = linkedMapOf<String, Int>()
        var lastLetter: String? = null
        sorted.forEach { app ->
            val letter = GlowCategoryRules.sectionOf(app.title?.toString())
            if (letter != lastLetter) {
                lastLetter = letter
                sections[letter] = rows.size
                rows += Row.Header(letter)
                rows += Row.App(app, divider = false)
            } else {
                rows += Row.App(app, divider = true)
            }
        }
        if (hasPrivateSpace?.invoke() == true && onShowAllApps != null) rows += Row.PrivateSpace

        val animate = animateIn && GlowGlass.animationsEnabled()
        val overlay = FrameLayout(context).apply {
            alpha = if (animate) 0f else 1f
            isClickable = true
        }
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val back = GlowGlass.pill(context, context.getString(R.string.glow_library_categories), PILL_HEIGHT_DP).apply {
            setOnClickListener { closeList(true) }
        }
        column.addView(back, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.END
            marginEnd = dp(SIDE_PADDING_DP)
        })

        val layoutManager = LinearLayoutManager(context)
        val list = RecyclerView(context).apply {
            this.layoutManager = layoutManager
            itemAnimator = null
            isVerticalScrollBarEnabled = false
            app.lawnchair.views.GlowScroll.apply(this)
            clipToPadding = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(32))
            setPadding(0, 0, 0, bottomInset + dp(24))
            adapter = ListAdapter(rows)
        }
        column.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        overlay.addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // Index strip: tap or slide over a letter to jump to its section (TalkBack users scroll the list)
        // One slot is about 15dp; with Latin and Cyrillic names there can be ~60 letters,
        // so the strip is condensed with dots when they don't fit (like iOS)
        val stripHeight = height - dp(GlowGlass.MIN_TOUCH_DP + 4) - bottomInset - dp(24)
        val entries = GlowCategoryRules.condensedIndex(sections.keys.toList(), (stripHeight / dp(18)).coerceAtLeast(3))
        val letters = entries.map { it.second }
        val bubble = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GlowGlass.drawable(context, dp(36).toFloat(), GlowGlass.Level.CARD)
            visibility = GONE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val index = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            // The active letter grows out to the left of the strip
            clipChildren = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            entries.forEach { (label, _) ->
                addView(TextView(context).apply {
                    text = label
                    setTextColor(Color.argb(230, 255, 255, 255))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, GlowGlass.Type.CAPTION)
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    setShadowLayer(dp(2).toFloat(), 0f, 0f, 0x88000000.toInt())
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    // A little air between letters: easier to aim at, reads less like a smear
                    topMargin = dp(2)
                    bottomMargin = dp(2)
                })
            }
            var lastJump = -1
            var lit: View? = null
            val animateScrub = GlowGlass.animationsEnabled()
            setOnTouchListener { v, ev ->
                if (letters.isEmpty() || v.height == 0) return@setOnTouchListener false
                val group = v as LinearLayout
                val first = group.getChildAt(0)
                val last = group.getChildAt(group.childCount - 1)
                val span = (last.bottom - first.top).coerceAtLeast(1)
                val i = (((ev.y - first.top) / span) * letters.size).toInt().coerceIn(0, letters.size - 1)
                if (i != lastJump) {
                    lastJump = i
                    sections[letters[i]]?.let { scrubTo(list, layoutManager, it, animateScrub) }
                    bubble.text = letters[i]
                    if (bubble.visibility != VISIBLE || bubble.alpha < 1f) {
                        // The letter pops out of the middle of the screen...
                        val hidden = bubble.visibility != VISIBLE
                        bubble.animate().cancel()
                        bubble.visibility = VISIBLE
                        if (animateScrub) {
                            if (hidden) {
                                bubble.alpha = 0f
                                bubble.scaleX = 0.6f
                                bubble.scaleY = 0.6f
                            }
                            bubble.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(0)
                                .setDuration(GlowGlass.Motion.SHORT).setInterpolator(GlowGlass.Motion.POP).start()
                        } else {
                            bubble.alpha = 1f
                        }
                    } else if (animateScrub) {
                        // ...and gives a little bump at every new letter
                        bubble.animate().cancel()
                        bubble.scaleX = 1.12f
                        bubble.scaleY = 1.12f
                        bubble.animate().scaleX(1f).scaleY(1f).setStartDelay(0)
                            .setDuration(GlowGlass.Motion.SHORT).setInterpolator(GlowGlass.Motion.STANDARD).start()
                    }
                    // The letter under the finger grows and moves out from under it
                    val child = group.getChildAt(i)
                    if (child !== lit) {
                        lit?.let { highlightIndexLetter(it, false, animateScrub) }
                        child?.let { highlightIndexLetter(it, true, animateScrub) }
                        lit = child
                    }
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                    lastJump = -1
                    lit?.let { highlightIndexLetter(it, false, animateScrub) }
                    lit = null
                    // The letter lingers for a moment, then fades instead of blinking out
                    bubble.animate().cancel()
                    if (GlowGlass.animationsEnabled()) {
                        bubble.animate().alpha(0f).scaleX(0.8f).scaleY(0.8f).setStartDelay(250)
                            .setDuration(GlowGlass.Motion.SHORT).setInterpolator(GlowGlass.Motion.EXIT)
                            .withEndAction { bubble.visibility = GONE }.start()
                    } else {
                        bubble.visibility = GONE
                    }
                }
                v.parent?.requestDisallowInterceptTouchEvent(true)
                true
            }
        }
        // 44dp wide touch strip; the letters stay a narrow column at the edge
        overlay.addView(index, LayoutParams(dp(INDEX_TOUCH_WIDTH_DP), LayoutParams.MATCH_PARENT, Gravity.END).apply {
            topMargin = dp(GlowGlass.MIN_TOUCH_DP + 4)
            bottomMargin = bottomInset + dp(24)
        })
        overlay.addView(bubble, LayoutParams(dp(72), dp(72), Gravity.CENTER))

        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        listOverlay = overlay
        listView = list
        if (animate) {
            tiles.animate().alpha(0f).setDuration(GlowGlass.Motion.SHORT)
                .setInterpolator(GlowGlass.Motion.EXIT).start()
            overlay.translationY = dp(16).toFloat()
            overlay.animate().alpha(1f).translationY(0f).setDuration(GlowGlass.Motion.MEDIUM)
                .setInterpolator(GlowGlass.Motion.ENTER).start()
        } else {
            tiles.alpha = 0f
        }
    }

    private inner class ListAdapter(private val rows: List<Row>) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = when (rows[position]) {
            is Row.Header -> 0
            is Row.App -> 1
            Row.PrivateSpace -> 2
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val view = if (viewType == 2) {
                FrameLayout(context).apply {
                    setPadding(0, dp(20), 0, 0)
                    addView(
                        GlowGlass.pill(context, context.getString(R.string.glow_library_private_space), PILL_HEIGHT_DP + 4).apply {
                            setOnClickListener {
                                closeCategory(false)
                                onShowAllApps?.invoke()
                            }
                        },
                        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL),
                    )
                }
            } else if (viewType == 0) {
                TextView(context).apply {
                    setTextColor(Color.argb(220, 255, 255, 255))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, GlowGlass.Type.BUTTON)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(SIDE_PADDING_DP + 4), dp(14), 0, dp(4))
                    setShadowLayer(dp(2).toFloat(), 0f, dp(1).toFloat(), 0x66000000)
                    GlowGlass.asHeading(this)
                }
            } else {
                createListRow()
            }
            view.layoutParams = RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT,
                RecyclerView.LayoutParams.WRAP_CONTENT,
            )
            return object : RecyclerView.ViewHolder(view) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.Header -> (holder.itemView as TextView).text = row.letter
                is Row.App -> bindListRow(holder.itemView as LinearLayout, row.app, row.divider)
                Row.PrivateSpace -> Unit
            }
        }
    }

    private fun createListRow(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        isFocusable = true
        val ta = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
        foreground = ta.getDrawable(0)
        ta.recycle()
        setOnClickListener(launcher.itemOnClickListener)
        setOnLongClickListener { row ->
            val icon = ((row as ViewGroup).getChildAt(1) as ViewGroup).getChildAt(0)
                .let { (it as ViewGroup).getChildAt(0) }
            icon != null && launcher.allAppsItemLongClickListener.onLongClick(icon)
        }
        // divider
        addView(View(context).apply { setBackgroundColor(Color.argb(40, 255, 255, 255)) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxOf(1, (density * 0.5f).toInt())).apply {
                marginStart = dp(SIDE_PADDING_DP + 4 + 42 + 14)
                marginEnd = dp(INDEX_WIDTH_DP)
            })
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            minimumHeight = dp(GlowGlass.MIN_TOUCH_DP + 8)
            setPadding(dp(SIDE_PADDING_DP + 4), dp(6), dp(INDEX_WIDTH_DP), dp(6))
        }
        // A real launcher icon (scaled to 42dp) so long-press opens the usual menu and drag
        row.addView(FrameLayout(context).apply {
            clipChildren = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }, LinearLayout.LayoutParams(dp(42), dp(42)))
        row.addView(TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, GlowGlass.Type.BODY)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setShadowLayer(dp(2).toFloat(), 0f, dp(1).toFloat(), 0x66000000)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(14)
        })
        addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun bindListRow(view: LinearLayout, app: AppInfo, divider: Boolean) {
        // The launcher's click and long-press handlers read the ItemInfo from the tag
        view.tag = app
        view.contentDescription = app.contentDescription ?: app.title
        view.getChildAt(0).visibility = if (divider) VISIBLE else INVISIBLE
        val row = view.getChildAt(1) as LinearLayout
        val holder = row.getChildAt(0) as FrameLayout
        holder.removeAllViews()
        val icon = LayoutInflater.from(context)
            .inflate(R.layout.glow_list_icon, holder, false) as BubbleTextView
        icon.applyFromApplicationInfo(app)
        icon.setTextVisibility(false)
        // No vertical centring: it reserves room for the hidden label and lifts the icon
        icon.setCenterVertically(false)
        icon.compoundDrawablePadding = 0
        icon.setPadding(0, 0, 0, 0)
        icon.isClickable = false
        icon.isLongClickable = false
        icon.isFocusable = false
        // The layout draws the icon at 42dp itself (view scaling was ignored and showed
        // full-size icons that touched each other)
        holder.addView(icon, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        (row.getChildAt(1) as TextView).text = app.title
    }

    private fun closeList(animate: Boolean): Boolean {
        val overlay = listOverlay ?: return false
        listOverlay = null
        listView = null
        tiles.animate().cancel()
        if (animate && GlowGlass.animationsEnabled()) {
            tiles.animate().alpha(1f).setDuration(GlowGlass.Motion.MEDIUM)
                .setInterpolator(GlowGlass.Motion.STANDARD).start()
            overlay.animate().alpha(0f).translationY(dp(16).toFloat()).setDuration(GlowGlass.Motion.SHORT)
                .setInterpolator(GlowGlass.Motion.EXIT)
                .withEndAction { removeView(overlay) }.start()
        } else {
            tiles.alpha = 1f
            removeView(overlay)
        }
        return true
    }

    /** True while a category or the alphabetical list is open over the tiles. */
    fun hasOpenOverlay(): Boolean = folderOverlay != null || listOverlay != null

    /** An open category pages sideways, so the library's swipe-back must leave it alone. */
    fun isCategoryOpen(): Boolean = folderOverlay != null

    /** Closes an open category or the alphabetical list. Returns true if one was open. */
    fun closeCategory(animate: Boolean = true): Boolean {
        val closedList = closeList(animate)
        val overlay = folderOverlay ?: return closedList
        val card = folderCard
        val origin = folderOrigin?.get()
        folderOverlay = null
        folderCard = null
        folderOrigin = null
        if (animate && GlowGlass.animationsEnabled()) {
            // The card shrinks back into its tile while the blur and dim clear
            if (card != null) {
                card.animate().cancel()
                card.pivotX = 0f
                card.pivotY = 0f
                if (placeOnOrigin(card, origin, animate = true)) {
                    card.animate().alpha(0f).setStartDelay(GlowGlass.Motion.SHORT / 2)
                        .setDuration(GlowGlass.Motion.SHORT)
                        .setInterpolator(GlowGlass.Motion.STANDARD).start()
                }
            }
            overlay.animate().cancel()
            overlay.animate().alpha(0f).setDuration(GlowGlass.Motion.MEDIUM)
                .setInterpolator(GlowGlass.Motion.EXIT)
                .setUpdateListener { setTilesBlur(if (GlowGlass.canAffordBlur(context)) overlay.alpha else 0f) }
                .withEndAction {
                    setTilesBlur(0f)
                    removeView(overlay)
                }.start()
        } else {
            overlay.animate().cancel()
            setTilesBlur(0f)
            removeView(overlay)
        }
        return true
    }

    private var folderCard: View? = null
    private var folderOrigin: java.lang.ref.WeakReference<View>? = null
    private var blurRadius = 0f

    /**
     * Moves [card] (pivot at its top-left corner) onto [origin], the tile it opens from,
     * at once or as an animation. Returns false when there is no usable tile.
     */
    private fun placeOnOrigin(card: View, origin: View?, animate: Boolean = false): Boolean {
        if (origin == null || !origin.isAttachedToWindow || card.width == 0) return false
        val o = IntArray(2)
        val c = IntArray(2)
        origin.getLocationInWindow(o)
        // The card's untransformed position: its layout position inside the overlay
        (card.parent as View).getLocationInWindow(c)
        val scale = origin.width.toFloat() / card.width
        val tx = o[0] - (c[0] + card.left).toFloat()
        val ty = o[1] - (c[1] + card.top).toFloat()
        card.pivotX = 0f
        card.pivotY = 0f
        if (animate) {
            card.animate().translationX(tx).translationY(ty).scaleX(scale).scaleY(scale)
                .setDuration(GlowGlass.Motion.MEDIUM)
                .setInterpolator(GlowGlass.Motion.EXIT)
                .start()
        } else {
            card.translationX = tx
            card.translationY = ty
            card.scaleX = scale
            card.scaleY = scale
        }
        return true
    }

    /**
     * Scrubbing the A-Z index: glides to the section instead of jumping. A far section is
     * first jumped close to (a long glide would lag behind the finger), then glided into.
     */
    private fun scrubTo(list: RecyclerView, lm: LinearLayoutManager, position: Int, animate: Boolean) {
        list.stopScroll()
        if (!animate) {
            lm.scrollToPositionWithOffset(position, 0)
            return
        }
        val first = lm.findFirstVisibleItemPosition()
        if (first == RecyclerView.NO_POSITION) {
            lm.scrollToPositionWithOffset(position, 0)
            return
        }
        if (kotlin.math.abs(position - first) > SCRUB_GLIDE_ROWS) {
            val from = if (position > first) position - SCRUB_GLIDE_ROWS else position + SCRUB_GLIDE_ROWS
            lm.scrollToPositionWithOffset(from.coerceIn(0, (list.adapter?.itemCount ?: 1) - 1), 0)
        }
        val scroller = object : androidx.recyclerview.widget.LinearSmoothScroller(context) {
            override fun getVerticalSnapPreference() = SNAP_TO_START
            override fun calculateSpeedPerPixel(displayMetrics: android.util.DisplayMetrics) =
                SCRUB_MS_PER_INCH / displayMetrics.densityDpi
            override fun calculateTimeForDeceleration(dx: Int) =
                (calculateTimeForScrolling(dx) * 1.6f).toInt()
        }
        scroller.targetPosition = position
        lm.startSmoothScroll(scroller)
    }

    private fun highlightIndexLetter(letter: View, on: Boolean, animate: Boolean) {
        val scale = if (on) 1.6f else 1f
        val shift = if (on) -dp(14).toFloat() * (if (layoutDirection == LAYOUT_DIRECTION_RTL) -1 else 1) else 0f
        letter.animate().cancel()
        if (animate) {
            letter.animate().scaleX(scale).scaleY(scale).translationX(shift)
                .setDuration(GlowGlass.Motion.SHORT).setInterpolator(if (on) GlowGlass.Motion.POP else GlowGlass.Motion.STANDARD)
                .start()
        } else {
            letter.scaleX = scale
            letter.scaleY = scale
            letter.translationX = shift
        }
    }

    /** Blurs the tiles behind an open category; follows the fade smoothly, frame by frame. */
    private fun setTilesBlur(fraction: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val radius = 28 * density * fraction.coerceIn(0f, 1f)
        if (kotlin.math.abs(radius - blurRadius) < 0.5f && (radius == 0f) == (blurRadius == 0f)) return
        blurRadius = radius
        tiles.setRenderEffect(
            if (radius < 0.5f) null else RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP),
        )
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    companion object {
        private const val SIDE_PADDING_DP = 20
        /** Columns and visible rows of an open category (iOS folder style). */
        private const val CATEGORY_GRID = 3
        private const val CATEGORY_WIDTH_FRACTION = 0.8f
        /** Rows glided through when scrubbing; anything farther is jumped close to first. */
        private const val SCRUB_GLIDE_ROWS = 8
        /** LinearSmoothScroller's default is 25ms per inch; a scrub has to keep up with a finger. */
        private const val SCRUB_MS_PER_INCH = 9f
        private const val TOP_FADE_DP = 28
        private const val BOTTOM_FADE_DP = 40
        private const val TILE_GAP_DP = 18

        /** Spacing inside a tile, as a share of its width (about 14dp on a phone). */
        private const val TILE_SPACE_RATIO = 0.085f
        private const val TILE_RADIUS_RATIO = 0.17f
        private const val MINI_GAP_RATIO = 0.12f
        private const val PILL_HEIGHT_DP = 32
        private const val INDEX_WIDTH_DP = 30
        private const val INDEX_TOUCH_WIDTH_DP = 44
        private const val RECENT_COUNT = 8
        private const val RECENT_WINDOW_MS = 14L * 24 * 60 * 60 * 1000
        private const val REBUILD_DELAY_MS = 300L

        /** package -> group, filled once per package; cleared for packages that change. */
        private val groupCache = ConcurrentHashMap<String, String>()

        /** package -> first install time. */
        private val installCache = ConcurrentHashMap<String, Long>()

        private const val OVERRIDES_PREFS = "glow_library_categories"

        /** Library views alive right now, rebuilt when the user moves an app. */
        private val liveViews: MutableSet<GlowAppLibraryView> =
            java.util.Collections.newSetFromMap(java.util.WeakHashMap())

        private fun overrides(context: Context) =
            context.applicationContext.getSharedPreferences(OVERRIDES_PREFS, Context.MODE_PRIVATE)

        /** The folder the user picked for [pkg], or null when it is sorted automatically. */
        @JvmStatic
        fun userCategory(context: Context, pkg: String): String? =
            overrides(context).getString(pkg, null)?.takeIf { it in GROUP_LABELS }

        /**
         * Puts [pkg] in [group] for good, or back to automatic sorting when [group] is null,
         * and redraws the library.
         */
        @JvmStatic
        fun moveApp(context: Context, pkg: String, group: String?) {
            overrides(context).edit().apply {
                if (group == null) remove(pkg) else putString(pkg, group)
            }.apply()
            groupCache.remove(pkg)
            MAIN_EXECUTOR.execute { liveViews.toList().forEach { it.rebuild() } }
        }

        /** Folders an app can be moved to, as (key, label) in tile order. */
        @JvmStatic
        fun movableCategories(context: Context): List<Pair<String, String>> =
            GlowCategoryRules.MOVABLE_GROUPS.mapNotNull { key ->
                GROUP_LABELS[key]?.let { key to context.getString(it) }
            }

        /** Forgets what is cached about a package (call when it is installed again or updated). */
        @JvmStatic
        fun invalidatePackage(pkg: String) {
            groupCache.remove(pkg)
            installCache.remove(pkg)
        }

        /**
         * Apps of the personal and work profiles that the user has not hidden.
         * [isPrivate] filters out Private Space apps, which have their own locked section.
         */
        @JvmStatic
        fun visibleApps(context: Context, apps: Array<AppInfo>, isPrivate: Predicate<ItemInfo>?): List<AppInfo> {
            val hidden = runCatching {
                PreferenceManager2.getInstance(context).hiddenApps.firstCached()
            }.getOrDefault(emptySet())
            return apps.filter {
                isPrivate?.test(it) != true && it.toComponentKey().toString() !in hidden
            }
        }

        // Flowerpot categories merged into iOS-like groups
        private val POT_GROUPS = mapOf(
            "SOCIAL" to GlowCategoryRules.SOCIAL, "COMMUNICATION" to GlowCategoryRules.SOCIAL,
            "DATING" to GlowCategoryRules.SOCIAL,
            "ENTERTAINMENT" to GlowCategoryRules.ENTERTAINMENT, "VIDEO" to GlowCategoryRules.ENTERTAINMENT,
            "MUSIC" to GlowCategoryRules.ENTERTAINMENT, "COMICS" to GlowCategoryRules.ENTERTAINMENT,
            "EVENTS" to GlowCategoryRules.ENTERTAINMENT,
            "PHOTOGRAPHY" to GlowCategoryRules.CREATIVITY, "ART_AND_DESIGN" to GlowCategoryRules.CREATIVITY,
            "PERSONALIZATION" to GlowCategoryRules.CREATIVITY, "BEAUTY" to GlowCategoryRules.CREATIVITY,
            "PRODUCTIVITY" to GlowCategoryRules.PRODUCTIVITY, "BUSINESS" to GlowCategoryRules.PRODUCTIVITY,
            "FINANCE" to GlowCategoryRules.FINANCE,
            "TOOLS" to GlowCategoryRules.UTILITIES, "LIBRARIES_AND_DEMO" to GlowCategoryRules.UTILITIES,
            "WEATHER" to GlowCategoryRules.UTILITIES, "AUTO_AND_VEHICLES" to GlowCategoryRules.UTILITIES,
            "HOUSE_AND_HOME" to GlowCategoryRules.UTILITIES,
            "NEWS" to GlowCategoryRules.READING, "BOOKS_AND_REFERENCE" to GlowCategoryRules.READING,
            "SPORTS" to GlowCategoryRules.READING,
            "SHOPPING" to GlowCategoryRules.SHOPPING, "FOOD_AND_DRINK" to GlowCategoryRules.SHOPPING,
            "LIFESTYLE" to GlowCategoryRules.SHOPPING,
            "MAPS_AND_NAVIGATION" to GlowCategoryRules.TRAVEL,
            "HEALTH_AND_FITNESS" to GlowCategoryRules.HEALTH, "MEDICAL" to GlowCategoryRules.HEALTH,
            "PARENTING" to GlowCategoryRules.HEALTH,
            "GAME" to GlowCategoryRules.GAMES,
            "EDUCATION" to GlowCategoryRules.EDUCATION,
        )

        private val GROUP_LABELS = mapOf(
            GlowCategoryRules.SOCIAL to R.string.glow_library_social,
            GlowCategoryRules.ENTERTAINMENT to R.string.glow_library_entertainment,
            GlowCategoryRules.CREATIVITY to R.string.glow_library_creativity,
            GlowCategoryRules.PRODUCTIVITY to R.string.glow_library_productivity,
            GlowCategoryRules.FINANCE to R.string.glow_library_finance,
            GlowCategoryRules.UTILITIES to R.string.glow_library_utilities,
            GlowCategoryRules.READING to R.string.glow_library_reading,
            GlowCategoryRules.SHOPPING to R.string.glow_library_shopping,
            GlowCategoryRules.TRAVEL to R.string.glow_library_travel,
            GlowCategoryRules.HEALTH to R.string.glow_library_health,
            GlowCategoryRules.GAMES to R.string.glow_library_games,
            GlowCategoryRules.EDUCATION to R.string.glow_library_education,
            GlowCategoryRules.OTHER to R.string.glow_library_other,
        )

        private fun categorize(context: Context, apps: List<AppInfo>, pots: List<Flowerpot>): List<Category> {
            val pm = context.packageManager
            val picked = runCatching { overrides(context).all }.getOrDefault(emptyMap())
            val groups = linkedMapOf<String, MutableList<AppInfo>>()
            val assigned = HashSet<String>()

            // Flowerpot matches (package lists and broad intent rules, e.g. "anything with
            // search is a tool"): only a hint below the app's own category and keywords
            val potGroups = HashMap<String, String>()
            val uncached = apps.filter { it.targetPackage != null && !groupCache.containsKey(it.targetPackage) }
            if (uncached.isNotEmpty()) {
                for (pot in pots) {
                    val group = POT_GROUPS[pot.name.uppercase(Locale.ROOT)] ?: continue
                    val matched = runCatching { pot.categorizeApps(uncached).values.flatten() }.getOrDefault(emptyList())
                    for (app in matched) {
                        val pkg = app.targetPackage ?: continue
                        potGroups.putIfAbsent(pkg, group)
                    }
                }
            }

            // 1. well-known apps, 2. Android's own app category, 3. package/label keywords,
            // 4. Flowerpot, 5. system apps -> utilities
            for (app in libraryUnique(apps)) {
                val key = app.toComponentKey().toString()
                if (!assigned.add(key)) continue
                val pkg = app.targetPackage ?: continue
                val group = (picked[pkg] as? String)?.takeIf { it in GROUP_LABELS } ?: groupCache.getOrPut(pkg) {
                    val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
                    GlowCategoryRules.knownCategory(pkg)
                        ?: info?.let { androidCategory(it) }
                        ?: GlowCategoryRules.keywordCategory(pkg, app.title?.toString())
                        ?: potGroups[pkg]
                        ?: if (info != null && info.flags and ApplicationInfo.FLAG_SYSTEM != 0) {
                            GlowCategoryRules.UTILITIES
                        } else {
                            GlowCategoryRules.OTHER
                        }
                }
                groups.getOrPut(group) { mutableListOf() }.add(app)
            }

            val byTitle = compareBy<AppInfo> { it.title?.toString()?.lowercase(Locale.getDefault()) ?: "" }
            val result = mutableListOf<Category>()

            recentlyAdded(pm, libraryUnique(apps), context.packageName).takeIf { it.isNotEmpty() }?.let {
                result += Category("recent", context.getString(R.string.glow_library_recent), it)
            }
            groups.filterKeys { it != GlowCategoryRules.OTHER }
                .entries
                .sortedWith(
                    compareBy<Map.Entry<String, MutableList<AppInfo>>> {
                        GlowCategoryRules.TILE_ORDER.indexOf(it.key).let { i -> if (i < 0) Int.MAX_VALUE else i }
                    }.thenByDescending { it.value.size },
                )
                .forEach { (group, list) ->
                    val label = GROUP_LABELS[group] ?: R.string.glow_library_other
                    result += Category(group, context.getString(label), list.sortedWith(byTitle))
                }
            groups[GlowCategoryRules.OTHER]?.let {
                result += Category(GlowCategoryRules.OTHER, context.getString(R.string.glow_library_other), it.sortedWith(byTitle))
            }
            return result
        }

        /**
         * One entry per app for the library tiles. The same app can reach the launcher several
         * times: a clone ("Dual apps" / second space) or work-profile copy, or a second launcher
         * activity with the same name. Those looked like duplicate icons side by side in a
         * category, so only the first copy is kept, preferring the personal profile. Copies
         * stay reachable from the A–Z list and search, which keep their profile badge.
         */
        @JvmStatic
        fun libraryUnique(apps: List<AppInfo>): List<AppInfo> {
            val main = android.os.Process.myUserHandle()
            return apps
                .sortedBy { if (it.user == main) 0 else 1 } // stable: keeps the original order otherwise
                .distinctBy { app ->
                    val pkg = app.targetPackage ?: app.toComponentKey().toString()
                    pkg + "\u0000" + (app.title?.toString()?.trim()?.lowercase(Locale.ROOT) ?: "")
                }
        }

        private fun androidCategory(info: ApplicationInfo): String? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
            return when (info.category) {
                ApplicationInfo.CATEGORY_GAME -> GlowCategoryRules.GAMES
                ApplicationInfo.CATEGORY_AUDIO, ApplicationInfo.CATEGORY_VIDEO -> GlowCategoryRules.ENTERTAINMENT
                ApplicationInfo.CATEGORY_IMAGE -> GlowCategoryRules.CREATIVITY
                ApplicationInfo.CATEGORY_SOCIAL -> GlowCategoryRules.SOCIAL
                ApplicationInfo.CATEGORY_NEWS -> GlowCategoryRules.READING
                ApplicationInfo.CATEGORY_MAPS -> GlowCategoryRules.TRAVEL
                ApplicationInfo.CATEGORY_PRODUCTIVITY -> GlowCategoryRules.PRODUCTIVITY
                ApplicationInfo.CATEGORY_ACCESSIBILITY -> GlowCategoryRules.UTILITIES
                else -> null
            }
        }

        private fun recentlyAdded(pm: PackageManager, apps: List<AppInfo>, ownPackage: String): List<AppInfo> {
            val now = System.currentTimeMillis()
            return apps.mapNotNull { app ->
                val pkg = app.targetPackage ?: return@mapNotNull null
                // Glow itself is always "new" right after it is installed; it is not news
                if (pkg == ownPackage) return@mapNotNull null
                val installed = installCache.getOrPut(pkg) {
                    runCatching { pm.getPackageInfo(pkg, 0).firstInstallTime }.getOrDefault(0L)
                }
                if (installed <= 0L || now - installed > RECENT_WINDOW_MS) null else app to installed
            }
                .sortedByDescending { it.second }
                .distinctBy { it.first.toComponentKey() }
                .take(RECENT_COUNT)
                .map { it.first }
        }
    }
}
