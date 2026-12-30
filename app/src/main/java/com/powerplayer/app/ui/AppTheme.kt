package com.powerplayer.app.ui

import android.app.Activity
import android.content.Context
import android.util.TypedValue
import com.powerplayer.app.R
import com.powerplayer.app.data.PlayerPrefs

/** Applies the accent colour and Pure black choice from Settings › Appearance. */
object AppTheme {
    val accentNames = listOf("Orange", "Blue", "Green")

    /** @param seasonBackground the screen shows the season background: see-through cards, lighter text. */
    fun apply(activity: Activity, seasonBackground: Boolean = false) {
        val prefs = PlayerPrefs(activity)
        val accent = when (prefs.accent) { 1 -> R.style.Accent_Blue; 2 -> R.style.Accent_Green; else -> R.style.Accent_Orange }
        activity.theme.applyStyle(accent, true)
        if (prefs.pureBlack) activity.theme.applyStyle(R.style.Ground_PureBlack, true)
        if (Tv.isTv(activity)) activity.theme.applyStyle(R.style.TvHighlight, true)
        if (seasonBackground) activity.theme.applyStyle(
            when (prefs.accent) {
                1 -> R.style.SeasonBackground_Blue
                2 -> R.style.SeasonBackground_Green
                else -> R.style.SeasonBackground_Orange
            }, true
        )
    }

    fun color(context: Context, attr: Int): Int {
        val tv = TypedValue()
        context.theme.resolveAttribute(attr, tv, true)
        return tv.data
    }
}
