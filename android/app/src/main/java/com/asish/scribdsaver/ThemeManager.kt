package com.asish.scribdsaver

import android.content.Context
import android.graphics.Color

/**
 * Theme system per the reference mockups: flat minimal, off-white cards,
 * black active elements, yellow accents. Dark mode is the DEFAULT.
 * All shape drawables are solid white and get recolored via backgroundTintList.
 */
object ThemeManager {

    class Pal(
        val bg: Int,          // window background
        val card: Int,        // cards / surfaces
        val primary: Int,     // active pill buttons / active tab / SCRIBD badge
        val onPrimary: Int,   // text on primary
        val soft: Int,        // inactive pills
        val onSoft: Int,      // text on soft
        val text: Int,        // primary text
        val text2: Int,       // secondary text
        val accent: Int,      // yellow accent (chips, STUDOCU badge, highlights)
        val onAccent: Int,
        val accentText: Int,  // readable accent for TEXT ("See all" etc.)
        val errBg: Int,
        val errText: Int
    )

    val LIGHT = Pal(
        bg = Color.parseColor("#F4F3F0"),
        card = Color.parseColor("#FCFBF9"),
        primary = Color.parseColor("#111111"),
        onPrimary = Color.parseColor("#FFFFFF"),
        soft = Color.parseColor("#E9E7E2"),
        onSoft = Color.parseColor("#111111"),
        text = Color.parseColor("#111111"),
        text2 = Color.parseColor("#8A8A8E"),
        accent = Color.parseColor("#FFD84D"),
        onAccent = Color.parseColor("#111111"),
        accentText = Color.parseColor("#8A6D1F"), // coffee-dark: yellow text is unreadable on light
        errBg = Color.parseColor("#F8DEDE"),
        errText = Color.parseColor("#B05A5A")
    )

    val DARK = Pal(
        bg = Color.parseColor("#101010"),
        card = Color.parseColor("#1C1C1E"),
        primary = Color.parseColor("#FFFFFF"),
        onPrimary = Color.parseColor("#111111"),
        soft = Color.parseColor("#26262A"),
        onSoft = Color.parseColor("#F5F5F5"),
        text = Color.parseColor("#F5F5F5"),
        text2 = Color.parseColor("#9A9AA0"),
        accent = Color.parseColor("#FFD84D"),
        onAccent = Color.parseColor("#111111"),
        accentText = Color.parseColor("#FFD84D"), // yellow is readable on dark
        errBg = Color.parseColor("#3A2424"),
        errText = Color.parseColor("#F0A3A3")
    )

    fun isDark(context: Context): Boolean =
        context.getSharedPreferences("scribdsaver", Context.MODE_PRIVATE)
            .getBoolean("dark_mode", true) // dark is the default theme

    fun current(context: Context): Pal = if (isDark(context)) DARK else LIGHT

    fun setDark(context: Context, dark: Boolean) {
        context.getSharedPreferences("scribdsaver", Context.MODE_PRIVATE)
            .edit().putBoolean("dark_mode", dark).apply()
    }
}
