package com.powerplayer.app.ui

import android.app.Activity
import android.content.Context
import android.util.TypedValue
import com.powerplayer.app.R
import com.powerplayer.app.data.PlayerPrefs

/** Applies the accent colour and Pure black choice from Settings › Appearance. */
object AppTheme {
    val accentNames = listOf("Orange", "Blue", "Green")

    fun apply(activity: Activity) {
        val prefs = PlayerPrefs(activity)
        val accent = when (prefs.accent) { 1 -> R.style.Accent_Blue; 2 -> R.style.Accent_Green; else -> R.style.Accent_Orange }
        activity.theme.applyStyle(accent, true)
        if (prefs.pureBlack) activity.theme.applyStyle(R.style.Ground_PureBlack, true)
    }

    fun color(context: Context, attr: Int): Int {
        val tv = TypedValue()
        context.theme.resolveAttribute(attr, tv, true)
        return tv.data
    }
}
