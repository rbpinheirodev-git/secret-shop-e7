package com.secretshopcat

import android.content.Context

class Settings(context: Context) {
    private val p = context.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    fun itemOn(item: Item) = p.getBoolean("item_${item.key}", item.default)
    fun setItem(item: Item, on: Boolean) = p.edit().putBoolean("item_${item.key}", on).apply()

    /** Skystones to spend (3 per refresh). Older installs keep the number of refreshes they had. */
    var stones: Int
        get() = p.getInt("stones", p.getInt("refreshes", 100) * REFRESH_COST)
        set(v) = p.edit().putInt("stones", v.coerceIn(REFRESH_COST, 999_999)).apply()

    /** True when the game UI is stretched over the whole screen instead of a centred 16:9 area. */
    var stretch: Boolean
        get() = p.getBoolean("stretch", false)
        set(v) = p.edit().putBoolean("stretch", v).apply()

    var slow: Boolean
        get() = p.getBoolean("slow", false)
        set(v) = p.edit().putBoolean("slow", v).apply()

    /** Preferred language code ("auto", "en", "pt", "zh", "ko", "ja", "es"). */
    var langCode: String
        get() = p.getString("lang", "auto") ?: "auto"
        set(v) = p.edit().putString("lang", v).apply()

    fun resolvedLanguage(context: Context): Language {
        val code = langCode
        return if (code == "auto") {
            Language.detectSystem(context)
        } else {
            Language.fromCode(code)
        }
    }
}