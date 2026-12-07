package com.secretshopcat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.opencv.android.OpenCVLoader
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.Point as CvPoint
import org.opencv.core.Scalar
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val BG = 0xF00A1328.toInt()
private const val PANEL = 0xFF111F3D.toInt()
private const val ACCENT = 0xFF3B82F6.toInt()
private const val TEXT = 0xFFDBE7FF.toInt()
private const val MUTED = 0xFF7F93B8.toInt()
private const val GOLD = 0xFFFFD666.toInt()
private const val OK = 0xFF7EE2A8.toInt()
private const val BAD = 0xFFFF8DA1.toInt()

class OverlayService : Service() {
    companion object {
        @Volatile var running = false
    }

    private lateinit var wm: WindowManager
    private lateinit var settings: Settings
    private lateinit var lang: Language
    private val ui = Handler(Looper.getMainLooper())

    private var projection: MediaProjection? = null
    private var capturer: Capturer? = null
    private var models: Map<Item, Mat> = emptyMap()
    private var screens: Map<String, Mat> = emptyMap()

    private var botThread: Thread? = null
    @Volatile private var stopFlag = false
    @Volatile private var activeBot: Bot? = null
    @Volatile private var working = false

    // views
    private lateinit var root: LinearLayout
    private lateinit var contentBox: LinearLayout
    private lateinit var panelScroll: ScrollView
    private var typing = false
    private lateinit var miniBar: LinearLayout
    private lateinit var miniActions: LinearLayout
    private lateinit var miniCat: ImageView
    private lateinit var miniOptsBtn: TextView
    private lateinit var miniQuitBtn: TextView
    private lateinit var rootParams: WindowManager.LayoutParams
    private lateinit var miniParams: WindowManager.LayoutParams
    private lateinit var cat: ImageView
    private lateinit var optsBtn: TextView
    private lateinit var hideBtn: TextView
    private lateinit var quitBtn: TextView
    private lateinit var status: TextView
    private lateinit var stats: TextView
    private lateinit var pauseConfirmBox: LinearLayout
    private lateinit var pauseConfirmTv: TextView
    private lateinit var pauseYesBtn: TextView
    private lateinit var pauseNoBtn: TextView
    private lateinit var settingsBox: LinearLayout
    private lateinit var langBtn: TextView
    private lateinit var stonesLabel: TextView
    private lateinit var stonesInput: EditText
    private lateinit var stonesNote: TextView
    private lateinit var stretchCheck: CheckBox
    private lateinit var slowCheck: CheckBox
    private lateinit var startBtn: TextView
    private lateinit var lookBtn: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun t(key: String, vararg args: Any): String = I18n.t(key, lang, *args)

    private fun viewportSize(): Point {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            Point(bounds.width(), bounds.height())
        } else {
            val dm = resources.displayMetrics
            Point(dm.widthPixels, dm.heightPixels)
        }
    }

    private fun responsivePanelWidth(): Int {
        val size = viewportSize()
        val shortest = minOf(size.x, size.y)
        val ratio = if (size.x >= size.y) 0.34f else 0.72f
        val raw = (size.x * ratio).toInt()
        val maxByScreen = (shortest * 0.92f).toInt()
        val upper = maxOf(dp(210), minOf(dp(380), maxByScreen))
        return raw.coerceIn(dp(210), upper)
    }

    private fun responsiveMaxHeight(): Int {
        val size = viewportSize()
        val factor = if (size.x >= size.y) 0.72f else 0.52f
        return (size.y * factor).toInt().coerceAtLeast(dp(120))
    }

    private fun applyScrollHeight() {
        if (!::panelScroll.isInitialized || !::contentBox.isInitialized) return
        val maxH = responsiveMaxHeight()
        val panelW = if (::rootParams.isInitialized && rootParams.width > 0) rootParams.width else responsivePanelWidth()
        val innerW = (panelW - dp(20)).coerceAtLeast(dp(120))
        val widthSpec = View.MeasureSpec.makeMeasureSpec(innerW, View.MeasureSpec.AT_MOST)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        contentBox.measure(widthSpec, heightSpec)
        val desiredH = contentBox.measuredHeight.coerceIn(dp(56), maxH)
        val lp = panelScroll.layoutParams as? LinearLayout.LayoutParams
            ?: LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, desiredH)
        lp.width = LinearLayout.LayoutParams.MATCH_PARENT
        lp.height = desiredH
        panelScroll.layoutParams = lp
    }

    private fun clampOverlay(params: WindowManager.LayoutParams, view: View) {
        val size = viewportSize()
        val w = if (view.width > 0) view.width else view.measuredWidth
        val h = if (view.height > 0) view.height else view.measuredHeight
        val margin = dp(6)
        val maxX = (size.x - w - margin).coerceAtLeast(margin)
        val maxY = (size.y - h - margin).coerceAtLeast(margin)
        params.x = params.x.coerceIn(margin, maxX)
        params.y = params.y.coerceIn(margin, maxY)
    }

    private fun refreshPanelBounds() {
        if (!::root.isInitialized || !::rootParams.isInitialized) return
        rootParams.width = responsivePanelWidth()
        applyScrollHeight()
        if (root.parent != null) {
            root.post {
                applyScrollHeight()
                clampOverlay(rootParams, root)
                if (root.parent != null) wm.updateViewLayout(root, rootParams)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (working && (newConfig.orientation == Configuration.ORIENTATION_PORTRAIT || capturer?.isPortrait() == true)) {
            stopFlag = true
            ui.post { setStatus(t("status_need_landscape"), BAD) }
        }
        refreshPanelBounds()
        if (::miniBar.isInitialized && ::miniParams.isInitialized && miniBar.parent != null) {
            miniBar.post {
                clampOverlay(miniParams, miniBar)
                if (miniBar.parent != null) wm.updateViewLayout(miniBar, miniParams)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) return START_NOT_STICKY
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        settings = Settings(this)
        lang = settings.resolvedLanguage(this)

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notification(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, notification())
        }
        if (!OpenCVLoader.initLocal()) { stopSelf(); return START_NOT_STICKY }

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(code, data)
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { ui.post { setStatus(t("status_capture_ended"), BAD); shutdown() } }
        }, ui)
        projection = mp
        capturer = Capturer(this, mp, settings)

        try { loadModels() } catch (_: Exception) { stopSelf(); return START_NOT_STICKY }
        buildUi()
        running = true
        setStatus(t("status_ready_shop"), MUTED)
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- setup

    private fun notification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("cat", "itu's bot", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(this, "cat")
            .setContentTitle(t("notif_title"))
            .setContentText(t("notif_text"))
            .setSmallIcon(R.drawable.cat)
            .build()
    }

    private fun readModel(name: String): Mat {
        val bytes = assets.open("modelos/$name").use { it.readBytes() }
        val m = MatOfByte(*bytes)
        val img = Imgcodecs.imdecode(m, Imgcodecs.IMREAD_COLOR)
        m.release()
        return img
    }

    private fun loadModels() {
        models = ITEMS.associateWith { readModel(it.file) }
        val s = HashMap<String, Mat>()
        s["shop"] = readModel("loja_renovar.png")
        s["top"] = readModel("moeda_topo.png")
        s["confirm"] = readModel("dialogo_confirmar.png")
        s["buy"] = readModel("dialogo_comprar.png")
        for (item in ITEMS) if (item.priceThreshold != null) {
            s["price_${item.key}"] = readModel("preco_${if (item.key == "bookmark") "marca" else "medalha"}.png")
            s["dialog_price_${item.key}"] = readModel("janela_preco_${if (item.key == "bookmark") "marca" else "medalha"}.png")
        }
        screens = s
    }

    // ---------------------------------------------------------------- UI

    private fun pill(color: Int, radius: Int = 3): GradientDrawable =
        GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }

    private fun label(text: String, size: Float = 12f, color: Int = TEXT, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            typeface = if (bold) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.MONOSPACE
        }

    private fun smallBtn(text: String, onTap: () -> Unit) = label(text, 13f, TEXT, true).apply {
        setPadding(dp(6), dp(2), dp(6), dp(2)); gravity = Gravity.CENTER
        setOnClickListener { onTap() }
    }

    private fun bigBtn(text: String, color: Int, onTap: () -> Unit) = label(text, 13f, Color.WHITE, true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(9), dp(8), dp(9))
        background = pill(color)
        setOnClickListener { onTap() }
    }

    private fun check(text: String, checked: Boolean, onChange: (Boolean) -> Unit) = CheckBox(this).apply {
        this.text = text; textSize = 12f; setTextColor(TEXT)
        buttonTintList = ColorStateList.valueOf(ACCENT)
        isChecked = checked
        setOnCheckedChangeListener { _, v -> onChange(v) }
    }

    private fun layoutParams(): WindowManager.LayoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START; x = dp(8); y = dp(8) }

    /** Lets a view drag the window; a short press without movement counts as a tap. */
    private fun makeDraggable(handle: View, params: WindowManager.LayoutParams, target: View, onTap: (() -> Unit)? = null) {
        var sx = 0f; var sy = 0f; var px = 0; var py = 0; var moved = false
        handle.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; px = params.x; py = params.y; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - sx).toInt(); val dy = (e.rawY - sy).toInt()
                    if (Math.abs(dx) > dp(4) || Math.abs(dy) > dp(4)) moved = true
                    if (moved) {
                        params.x = px + dx
                        params.y = py + dy
                        clampOverlay(params, target)
                        if (target.parent != null) wm.updateViewLayout(target, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> { if (!moved) onTap?.invoke(); true }
                else -> false
            }
        }
    }

    private fun refreshLabels() {
        optsBtn.text = t("opts")
        hideBtn.text = t("hide_btn")
        quitBtn.text = t("quit_btn")
        miniOptsBtn.text = t("opts")
        miniQuitBtn.text = t("quit_btn")
        pauseConfirmTv.text = t("pause_confirm_msg")
        pauseYesBtn.text = t("yes_btn")
        pauseNoBtn.text = t("no_btn")
        langBtn.text = t("lang_button", lang.label)
        stonesLabel.text = t("stones_label")
        stretchCheck.text = t("stretch_label")
        slowCheck.text = t("slow_label")
        startBtn.text = if (working) t("stop") else t("start")
        lookBtn.text = t("look_btn")
        showStonesNote()
        refreshStats()
    }

    private fun buildUi() {
        // --- compact bar (shown when minimised; expands to show options & quit)
        miniBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pill(BG, 3).apply { setStroke(dp(2), ACCENT) }
            setPadding(dp(4), dp(4), dp(6), dp(4))
        }
        miniCat = ImageView(this).apply { setImageDrawable(catA) }
        miniActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        miniOptsBtn = label("", 12f, TEXT, true).apply {
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = pill(0xFF1E3A6B.toInt())
            setOnClickListener {
                miniActions.visibility = View.GONE
                showPanel(true)
            }
        }
        miniQuitBtn = label("", 12f, Color.WHITE, true).apply {
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = pill(0xFFE0566F.toInt())
            setOnClickListener {
                if (working) stopFlag = true
                shutdown()
            }
        }
        miniActions.addView(miniOptsBtn, LinearLayout.LayoutParams(-2, -2).apply {
            marginStart = dp(6)
            marginEnd = dp(6)
        })
        miniActions.addView(miniQuitBtn, LinearLayout.LayoutParams(-2, -2))
        miniBar.addView(miniCat, LinearLayout.LayoutParams(dp(36), dp(36)))
        miniBar.addView(miniActions, LinearLayout.LayoutParams(-2, -2))

        miniParams = layoutParams().apply { x = dp(8); y = dp(8) }
        makeDraggable(miniCat, miniParams, miniBar) {
            miniActions.visibility = if (miniActions.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            miniBar.post {
                clampOverlay(miniParams, miniBar)
                if (miniBar.parent != null) wm.updateViewLayout(miniBar, miniParams)
            }
        }

        // --- panel
        root = Panel(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pill(BG, 3).apply { setStroke(dp(2), ACCENT) }
            setPadding(dp(10), dp(8), dp(10), dp(10))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        cat = ImageView(this).apply { setImageDrawable(catA) }
        optsBtn = smallBtn("") {
            if (working) {
                pauseConfirmBox.visibility = if (pauseConfirmBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                refreshPanelBounds()
            } else {
                pauseConfirmBox.visibility = View.GONE
                settingsBox.visibility = if (settingsBox.visibility == View.GONE) View.VISIBLE else View.GONE
                refreshPanelBounds()
            }
        }
        hideBtn = smallBtn("") { showPanel(false) }
        quitBtn = smallBtn("") { if (working) stopFlag = true; shutdown() }
        header.addView(cat, LinearLayout.LayoutParams(dp(32), dp(32)))
        header.addView(label("  itu's bot", 13f, TEXT, true), LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(optsBtn)
        header.addView(hideBtn)
        header.addView(quitBtn)
        root.addView(header)
        rootParams = layoutParams()
        makeDraggable(header, rootParams, root)

        contentBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        status = label("", 12f, MUTED).apply { setPadding(0, dp(6), 0, dp(2)); maxLines = 4 }
        stats = label("", 12f, GOLD)
        contentBox.addView(status)
        contentBox.addView(stats)

        // --- pause confirmation box when opts is tapped during an active run
        pauseConfirmBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pill(0xFF16274D.toInt()).apply { setStroke(dp(2), ACCENT) }
            setPadding(dp(10), dp(10), dp(10), dp(10))
            visibility = View.GONE
        }
        pauseConfirmTv = label("", 12f, TEXT, true)
        pauseConfirmBox.addView(pauseConfirmTv)

        val confirmActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pauseYesBtn = bigBtn("", ACCENT) {
            pauseConfirmBox.visibility = View.GONE
            if (working) {
                stopFlag = true
                setStatus(t("status_stopping"), MUTED)
            }
            settingsBox.visibility = View.VISIBLE
            refreshPanelBounds()
        }
        pauseNoBtn = bigBtn("", 0xFF1E3A6B.toInt()) {
            pauseConfirmBox.visibility = View.GONE
            showPanel(false)
        }
        confirmActions.addView(pauseYesBtn, LinearLayout.LayoutParams(0, -2, 1f).apply {
            topMargin = dp(8)
            marginEnd = dp(6)
        })
        confirmActions.addView(pauseNoBtn, LinearLayout.LayoutParams(0, -2, 1f).apply {
            topMargin = dp(8)
        })
        pauseConfirmBox.addView(confirmActions)
        contentBox.addView(pauseConfirmBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        settingsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pill(PANEL)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            visibility = View.GONE
        }
        langBtn = bigBtn("", 0xFF1E3A6B.toInt()) {
            lang = Language.next(lang)
            settings.langCode = lang.code
            refreshLabels()
            refreshPanelBounds()
        }.apply {
            setPadding(dp(6), dp(6), dp(6), dp(6))
            textSize = 11f
        }
        settingsBox.addView(langBtn, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })

        for (item in ITEMS) settingsBox.addView(check(item.name, settings.itemOn(item)) { settings.setItem(item, it) })
        val stonesRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        stonesLabel = label("", 12f)
        stonesRow.addView(stonesLabel, LinearLayout.LayoutParams(0, -2, 1f))
        stonesInput = EditText(this).apply {
            setText(settings.stones.toString())
            textSize = 13f
            setTextColor(GOLD)
            setHintTextColor(MUTED)
            hint = "300"
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            gravity = Gravity.CENTER
            filters = arrayOf(InputFilter.LengthFilter(6))
            background = pill(0xFF08101F.toInt()).apply { setStroke(dp(1), ACCENT) }
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setSelectAllOnFocus(true)
            setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_DOWN && !typing) enableTyping(true); false }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) { finishTyping(); true } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { showStonesNote() }
            })
        }
        stonesRow.addView(stonesInput, LinearLayout.LayoutParams(dp(96), -2))
        settingsBox.addView(stonesRow)
        stonesNote = label("", 11f, MUTED).apply { gravity = Gravity.END }
        settingsBox.addView(stonesNote)
        stretchCheck = check("", settings.stretch) { settings.stretch = it }
        slowCheck = check("", settings.slow) { settings.slow = it }
        settingsBox.addView(stretchCheck)
        settingsBox.addView(slowCheck)
        contentBox.addView(settingsBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        startBtn = bigBtn("", ACCENT) { toggleRun() }
        lookBtn = bigBtn("", 0xFF1E3A6B.toInt()) { look() }
        row.addView(startBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        row.addView(lookBtn, LinearLayout.LayoutParams(0, -2, 1f))
        contentBox.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        panelScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isFillViewport = false
            addView(
                contentBox,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        root.addView(
            panelScroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        refreshLabels()
        rootParams.width = responsivePanelWidth()
        applyScrollHeight()
        wm.addView(root, rootParams)
        startBob(false)
    }

    /** The panel normally never takes focus (so the game keeps it). While typing, it does, so the keyboard can open. */
    private fun enableTyping(on: Boolean) {
        if (root.parent == null || typing == on) return
        typing = on
        val flags = rootParams.flags
        rootParams.flags = if (on) flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        else flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        wm.updateViewLayout(root, rootParams)
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (on) {
            ui.postDelayed({
                if (typing) { stonesInput.requestFocus(); imm.showSoftInput(stonesInput, InputMethodManager.SHOW_IMPLICIT) }
            }, 150)
        } else {
            stonesInput.clearFocus()
            imm.hideSoftInputFromWindow(stonesInput.windowToken, 0)
        }
    }

    /** Saves the typed number (if it is a valid one) and gives focus back to the game. */
    private fun finishTyping() {
        val typed = stonesInput.text.toString().toIntOrNull()
        if (typed != null && typed >= REFRESH_COST) settings.stones = typed
        stonesInput.setText(settings.stones.toString())
        enableTyping(false)
        showStonesNote()
    }

    private fun showStonesNote() {
        val typed = stonesInput.text.toString().toIntOrNull()
        stonesNote.text = if (typed == null || typed < REFRESH_COST) {
            t("min_stones_note", REFRESH_COST)
        } else {
            t("refreshes_eq_fmt", typed / REFRESH_COST)
        }
    }

    private inner class Panel(context: Context) : LinearLayout(context) {
        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (!hasWindowFocus && typing) finishTyping()
            if (hasWindowFocus) refreshPanelBounds()
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (typing && event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP) finishTyping()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    private fun showPanel(show: Boolean) {
        if (show) {
            if (typing) finishTyping()
            miniActions.visibility = View.GONE
            if (miniBar.parent != null) wm.removeView(miniBar)
            if (root.parent == null) {
                rootParams.width = responsivePanelWidth()
                applyScrollHeight()
                wm.addView(root, rootParams)
                refreshPanelBounds()
            } else {
                refreshPanelBounds()
            }
        } else {
            if (typing) finishTyping()
            pauseConfirmBox.visibility = View.GONE
            miniActions.visibility = View.GONE
            if (root.parent != null) wm.removeView(root)
            if (miniBar.parent == null) {
                wm.addView(miniBar, miniParams)
                miniBar.post {
                    clampOverlay(miniParams, miniBar)
                    if (miniBar.parent != null) wm.updateViewLayout(miniBar, miniParams)
                }
            }
        }
    }

    private fun pixel(id: Int) = android.graphics.drawable.BitmapDrawable(
        resources, android.graphics.BitmapFactory.decodeResource(resources, id),
    ).apply { isFilterBitmap = false }

    private val catA by lazy { pixel(R.drawable.cat_a) }
    private val catB by lazy { pixel(R.drawable.cat_b) }
    private var fastCat = false
    private var blink = false
    private val frameTick = object : Runnable {
        override fun run() {
            blink = !blink
            val frame = if (blink) catB else catA
            if (::cat.isInitialized) cat.setImageDrawable(frame)
            if (::miniCat.isInitialized) miniCat.setImageDrawable(frame)
            ui.postDelayed(this, if (fastCat) 250L else if (blink) 180L else 1800L)
        }
    }

    private fun startBob(fast: Boolean) {
        fastCat = fast
        ui.removeCallbacks(frameTick)
        blink = false
        if (::cat.isInitialized) cat.setImageDrawable(catA)
        if (::miniCat.isInitialized) miniCat.setImageDrawable(catA)
        ui.postDelayed(frameTick, 600L)
    }

    private fun setStatus(text: String, color: Int = TEXT) { status.text = text; status.setTextColor(color) }

    private fun setRunningUi(on: Boolean) {
        stonesInput.isEnabled = !on
        startBtn.text = if (on) t("stop") else t("start")
        startBtn.background = pill(if (on) 0xFFE0566F.toInt() else ACCENT)
        startBob(on)
        if (on) {
            pauseConfirmBox.visibility = View.GONE
            settingsBox.visibility = View.GONE
            refreshPanelBounds()
        }
    }

    private fun refreshStats() {
        val bot = activeBot ?: return
        stats.text = t(
            "stats_fmt",
            bot.refreshes,
            bot.bought(ITEMS[0]) * ITEMS[0].quantity,
            bot.bought(ITEMS[1]) * ITEMS[1].quantity
        )
    }

    // ---------------------------------------------------------------- bot control

    private fun io() = object : GameIO {
        val cap = capturer!!
        override fun capture(): Mat {
            if (stopFlag) throw UserStop()
            if (cap.isPortrait()) {
                stopFlag = true
                throw Stop(t("status_need_landscape"))
            }
            return cap.capture()
        }
        override fun click(x: Int, y: Int) {
            val acc = BotAccessibilityService.instance ?: throw Stop(t("err_a11y_off"))
            if (stopFlag) throw UserStop()
            val p = cap.toScreen(x, y)
            acc.tap(p[0], p[1])
        }
        override fun drag(x: Int, y1: Int, y2: Int, slowness: Int) {
            val acc = BotAccessibilityService.instance ?: throw Stop(t("err_a11y_off"))
            if (stopFlag) throw UserStop()
            val a = cap.toScreen(x, y1)
            val b = cap.toScreen(x, y2)
            val level = slowness + if (settings.slow) 1 else 0
            acc.drag(a[0], a[1], b[1], 140L * (1 + 2 * level))
        }
        override fun wait(seconds: Double) {
            val scaled = if (settings.slow) seconds * 1.6 else seconds
            val end = System.nanoTime() + (scaled * 1e9).toLong()
            while (true) {
                if (stopFlag) throw UserStop()
                if (cap.isPortrait()) {
                    stopFlag = true
                    throw Stop(t("status_need_landscape"))
                }
                val left = end - System.nanoTime()
                if (left <= 0) return
                Thread.sleep(minOf(left / 1_000_000, 20L).coerceAtLeast(1L))
            }
        }
    }

    private fun toggleRun() {
        if (working) { stopFlag = true; setStatus(t("status_stopping"), MUTED); return }
        if (BotAccessibilityService.instance == null) {
            setStatus(t("status_need_a11y"), BAD); return
        }
        if (capturer?.isPortrait() == true) { setStatus(t("status_need_landscape"), BAD); return }
        val items = ITEMS.filter { settings.itemOn(it) }
        if (items.isEmpty()) { setStatus(t("status_need_item"), BAD); return }
        val typed = stonesInput.text.toString().toIntOrNull()
        if (typed == null || typed < REFRESH_COST) {
            settingsBox.visibility = View.VISIBLE
            refreshPanelBounds()
            setStatus(t("status_need_stones", REFRESH_COST), BAD); return
        }
        settings.stones = typed
        if (typing) finishTyping()
        startRun(items)
    }

    private fun startRun(items: List<Item>) {
        working = true; stopFlag = false
        setRunningUi(true)
        setStatus(t("status_starting"), TEXT)
        showPanel(false)
        val limits = Limits(stones = settings.stones)
        val gameIo = io()
        botThread = Thread {
            val bot = Bot(gameIo, models, screens, items) { msg -> ui.post { setStatus(msg, TEXT) } }
            activeBot = bot
            val ticker = object : Runnable {
                override fun run() {
                    refreshStats()
                    if (working) ui.postDelayed(this, 500)
                }
            }
            ui.post(ticker)
            var message: String
            var color = OK
            try {
                gameIo.wait(1.0)
                bot.run(limits)
                message = "${t("status_done")}\n" + bot.summary()
            } catch (_: UserStop) {
                message = "${t("status_stopped_user")}\n" + bot.summary(); color = MUTED
            } catch (e: Stop) {
                saveShot("stopped")
                message = (e.message ?: t("status_stopped_default")) + "\n" + bot.summary(); color = BAD
            } catch (e: Exception) {
                saveShot("error")
                val detail = "${e.javaClass.simpleName} ${e.message ?: ""}".trim()
                message = "${t("status_error_fmt", detail)}\n" + bot.summary(); color = BAD
            } finally {
                working = false
                ui.removeCallbacks(ticker)
            }
            ui.post { setRunningUi(false); refreshStats(); setStatus(message, color); showPanel(true) }
        }.also { it.isDaemon = true; it.start() }
    }

    /** Dry run: checks what the bot sees, taps nothing, saves an annotated picture. */
    private fun look() {
        if (working) {
            setStatus(t("status_stopping"), MUTED)
            return
        }
        Thread {
            var frame: Mat? = null
            var shot: Mat? = null
            try {
                Thread.sleep(250L)
                if (working) return@Thread
                frame = capturer!!.capture()
                val bot = Bot(io(), models, screens, ITEMS.filter { settings.itemOn(it) }) {}
                val (text, marks) = bot.look(frame)
                shot = frame.clone()
                for (m in marks) Imgproc.circle(shot, CvPoint(m[0].toDouble(), m[1].toDouble()), 18, Scalar(0.0, 0.0, 255.0), 3)
                val path = saveMat(shot, "look")
                val savedLine = path?.let { "\n${t("saved_path_fmt", it)}" } ?: ""
                ui.post { setStatus(text + savedLine, TEXT); refreshPanelBounds() }
            } catch (e: Stop) {
                ui.post { setStatus(e.message ?: t("status_look_fail"), BAD); refreshPanelBounds() }
            } catch (e: Exception) {
                ui.post { setStatus(t("status_look_err_fmt", e.message ?: ""), BAD); refreshPanelBounds() }
            } finally {
                try { shot?.release() } catch (_: Exception) {}
                try { frame?.release() } catch (_: Exception) {}
            }
        }.also { it.isDaemon = true; it.start() }
    }

    private fun saveShot(name: String) {
        try {
            capturer?.let { cap ->
                val mat = cap.capture()
                try { saveMat(mat, name) } finally { mat.release() }
            }
        } catch (_: Exception) {}
    }

    private fun saveMat(mat: Mat, name: String): String? {
        return try {
            val dir = File(getExternalFilesDir(null), "captures").apply { mkdirs() }
            val f = File(dir, "${name}_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.png")
            if (Imgcodecs.imwrite(f.absolutePath, mat)) f.absolutePath else null
        } catch (_: Exception) { null }
    }

    private fun shutdown() {
        stopFlag = true
        running = false
        ui.removeCallbacks(frameTick)
        try { if (::root.isInitialized && root.parent != null) wm.removeView(root) } catch (_: Exception) {}
        try { if (::miniBar.isInitialized && miniBar.parent != null) wm.removeView(miniBar) } catch (_: Exception) {}
        capturer?.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopFlag = true
        running = false
        super.onDestroy()
    }
}