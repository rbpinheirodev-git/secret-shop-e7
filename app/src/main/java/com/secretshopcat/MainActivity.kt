package com.secretshopcat

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

private const val REQ_CAPTURE = 42
private const val BG = 0xFF0A1328.toInt()
private const val PANEL = 0xFF111F3D.toInt()
private const val ACCENT = 0xFF3B82F6.toInt()
private const val TEXT = 0xFFDBE7FF.toInt()
private const val MUTED = 0xFF7F93B8.toInt()
private const val OK = 0xFF7EE2A8.toInt()
private const val BAD = 0xFFFF8DA1.toInt()

class MainActivity : Activity() {
    private lateinit var prefs: com.secretshopcat.Settings
    private lateinit var currentLang: Language

    private lateinit var langBtn: TextView
    private lateinit var subtitleTv: TextView

    private lateinit var card1TitleTv: TextView
    private lateinit var card1BodyTv: TextView
    private lateinit var overlayBtn: TextView
    private lateinit var overlayState: TextView

    private lateinit var card2TitleTv: TextView
    private lateinit var card2BodyTv: TextView
    private lateinit var accBtn: TextView
    private lateinit var accState: TextView

    private lateinit var card3TitleTv: TextView
    private lateinit var card3BodyTv: TextView
    private lateinit var startBtn: TextView

    private lateinit var discordTv: TextView
    private lateinit var youtubeTv: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun box(color: Int, r: Int = 4) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(r).toFloat()
    }

    private fun text(t: String, size: Float, color: Int = TEXT, bold: Boolean = false) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        typeface = if (bold) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.MONOSPACE
    }

    private fun button(t: String, color: Int, onTap: () -> Unit) = text(t, 14f, Color.WHITE, true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(12), dp(12), dp(12))
        background = box(color, 4)
        setOnClickListener { onTap() }
    }

    private fun t(key: String, vararg args: Any): String = I18n.t(key, currentLang, *args)

    private fun applyTexts() {
        langBtn.text = t("lang_button", currentLang.label)
        subtitleTv.text = t("subtitle")

        card1TitleTv.text = t("card1_title")
        card1BodyTv.text = t("card1_body")
        overlayBtn.text = t("allow_btn")

        card2TitleTv.text = t("card2_title")
        card2BodyTv.text = t("card2_body")
        accBtn.text = t("a11y_btn")

        card3TitleTv.text = t("card3_title")
        card3BodyTv.text = t("card3_body")
        startBtn.text = t("start_app_btn")

        discordTv.text = "${t("discord_label")}  discord.gg/EpUtBnFBbg"
        youtubeTv.text = "${t("youtube_label")}  youtube.com/@baloneybalobal"

        updatePermissionStates()
    }

    private fun updatePermissionStates() {
        val overlay = Settings.canDrawOverlays(this)
        overlayState.text = if (overlay) t("status_allowed") else t("overlay_not_allowed")
        overlayState.setTextColor(if (overlay) OK else BAD)

        val acc = accessibilityOn()
        accState.text = if (acc) t("status_on") else t("a11y_off_hint")
        accState.setTextColor(if (acc) OK else BAD)

        startBtn.alpha = if (overlay && acc) 1f else 0.5f
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = com.secretshopcat.Settings(this)
        currentLang = prefs.resolvedLanguage(this)

        window.statusBarColor = BG
        window.navigationBarColor = BG

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(28))
        }

        langBtn = button("", 0xFF1E3A6B.toInt()) {
            currentLang = Language.next(currentLang)
            prefs.langCode = currentLang.code
            applyTexts()
        }.apply {
            setPadding(dp(10), dp(8), dp(10), dp(8))
            textSize = 12f
        }
        col.addView(langBtn, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.END
            bottomMargin = dp(8)
        })

        col.addView(ImageView(this).apply {
            setImageDrawable(
                android.graphics.drawable.BitmapDrawable(
                    resources,
                    android.graphics.BitmapFactory.decodeResource(resources, R.drawable.cat_a)
                ).apply { isFilterBitmap = false }
            )
        }, LinearLayout.LayoutParams(dp(80), dp(80)).apply { gravity = Gravity.CENTER_HORIZONTAL })

        col.addView(text("itu's bot", 24f, TEXT, true).apply { gravity = Gravity.CENTER })

        subtitleTv = text("", 12f, MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(18))
        }
        col.addView(subtitleTv)

        fun card(titleTv: TextView, bodyTv: TextView, state: TextView?, btn: TextView?) {
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = box(PANEL).apply { setStroke(dp(2), 0xFF1E3A6B.toInt()) }
                setPadding(dp(14), dp(12), dp(14), dp(14))
            }
            c.addView(titleTv)
            c.addView(bodyTv.apply { setPadding(0, dp(2), 0, dp(6)) })
            state?.let { c.addView(it) }
            btn?.let { c.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }) }
            col.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }

        card1TitleTv = text("", 15f, TEXT, true)
        card1BodyTv = text("", 12f, MUTED)
        overlayState = text("", 12f, MUTED)
        overlayBtn = button("", 0xFF1E3A6B.toInt()) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        card(card1TitleTv, card1BodyTv, overlayState, overlayBtn)

        card2TitleTv = text("", 15f, TEXT, true)
        card2BodyTv = text("", 12f, MUTED)
        accState = text("", 12f, MUTED)
        accBtn = button("", 0xFF1E3A6B.toInt()) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        card(card2TitleTv, card2BodyTv, accState, accBtn)

        card3TitleTv = text("", 15f, TEXT, true)
        card3BodyTv = text("", 12f, MUTED)
        startBtn = button("", ACCENT) { startCapture() }
        card(card3TitleTv, card3BodyTv, null, startBtn)

        fun linkView(url: String): TextView = text("", 13f, ACCENT, true).apply {
            paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(10), dp(8), dp(10))
            setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: Exception) {
                }
            }
        }

        discordTv = linkView("https://discord.gg/EpUtBnFBbg")
        youtubeTv = linkView("https://www.youtube.com/@baloneybalobal")
        col.addView(discordTv, LinearLayout.LayoutParams(-1, -2))
        col.addView(youtubeTv, LinearLayout.LayoutParams(-1, -2))

        applyTexts()

        setContentView(ScrollView(this).apply {
            setBackgroundColor(BG)
            addView(col)
        })

        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    override fun onResume() {
        super.onResume()
        currentLang = prefs.resolvedLanguage(this)
        applyTexts()
    }

    private fun accessibilityOn(): Boolean {
        if (BotAccessibilityService.instance != null) return true
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return enabled.contains("$packageName/")
    }

    private fun startCapture() {
        if (!Settings.canDrawOverlays(this) || !accessibilityOn()) {
            onResume()
            return
        }
        if (OverlayService.running) {
            moveTaskToBack(true)
            return
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_CAPTURE && resultCode == RESULT_OK && data != null) {
            val i = Intent(this, OverlayService::class.java).putExtra("code", resultCode).putExtra("data", data)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            moveTaskToBack(true)
        }
    }
}