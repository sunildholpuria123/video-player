package com.powerplayer.app.ui.library

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.powerplayer.app.R
import com.powerplayer.app.data.PlayerPrefs
import com.powerplayer.app.databinding.FragmentSettingsBinding
import com.powerplayer.app.player.AudioPlaybackService
import com.powerplayer.app.player.VlcEngine
import com.powerplayer.app.ui.AppTheme
import com.powerplayer.app.ui.widget.PillSwitch

/**
 * Settings, laid out like the design: grey section label, rounded card, 44 dp rows.
 * Toggle rows use the pill switch; value rows cycle through their options on tap
 * (long lists open a picker); the Swipe row has three on/off chips.
 */
class SettingsFragment : Fragment() {

    private var _b: FragmentSettingsBinding? = null
    private val b get() = _b!!
    private lateinit var prefs: PlayerPrefs
    private val dp get() = resources.displayMetrics.density

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentSettingsBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        prefs = PlayerPrefs(requireContext())
        build()
    }

    private fun build() {
        // Keep the "Settings" title (first child), rebuild everything else.
        while (b.content.childCount > 1) b.content.removeViewAt(1)

        section("Playback") {
            value("Playback engine", listOf("Auto", "VLC", "ExoPlayer"), { prefs.playbackEngine }) { prefs.playbackEngine = it }
            toggle("Hardware decoding", { prefs.hardwareDecoding }) { prefs.hardwareDecoding = it }
            toggle("Resume where I left off", { prefs.resumeEnabled }) { prefs.resumeEnabled = it }
            toggle("Play in background", { prefs.playInBackground }) { prefs.playInBackground = it }
        }
        section("Subtitles") {
            toggle("Turn on subtitles automatically", { prefs.subtitlesAuto }) { prefs.subtitlesAuto = it }
            value("Text size", listOf("Small", "Medium", "Large"), { prefs.subtitleSize }) { prefs.subtitleSize = it }
            value("Preferred language", SUB_LANGUAGES.map { it.first }, { prefs.subtitleLanguage }) { prefs.subtitleLanguage = it }
        }
        section("Audio") {
            value("Volume boost limit", listOf("Off", "150%", "200%"), { prefs.boostLimit }) { prefs.boostLimit = it }
            val presets = listOf("Off") + VlcEngine.equalizerPresets(requireContext())
            value("Equalizer", presets, { prefs.eqPreset + 1 }) {
                prefs.eqPreset = it - 1
                AudioPlaybackService.applyEqualizerIfRunning(it - 1)
            }
        }
        section("Gestures") {
            chips("Swipe", listOf(
                Triple("Brightness", { prefs.swipeBrightness }, { v: Boolean -> prefs.swipeBrightness = v }),
                Triple("Volume", { prefs.swipeVolume }, { v: Boolean -> prefs.swipeVolume = v }),
                Triple("Seek", { prefs.swipeSeek }, { v: Boolean -> prefs.swipeSeek = v }),
            ))
            value("Double-tap skip", listOf("5 s", "10 s", "30 s"), { prefs.doubleTapSkip }) { prefs.doubleTapSkip = it }
            toggle("Hold volume keys to change song", { prefs.volumeKeysChangeSong }) {
                prefs.volumeKeysChangeSong = it
                AudioPlaybackService.refreshVolumeKeys()
            }
        }
        section("Storage") {
            action("Find duplicate files") {
                startActivity(android.content.Intent(requireContext(), com.powerplayer.app.ui.DuplicatesActivity::class.java))
            }
        }
        section("Appearance") {
            toggle("Season backgrounds", { prefs.seasonBackground }) {
                prefs.seasonBackground = it; requireActivity().recreate()
            }
            value("Theme", listOf("Dark", "Pure black"), { if (prefs.pureBlack) 1 else 0 }) {
                prefs.pureBlack = it == 1; requireActivity().recreate()
            }
            value("Accent colour", AppTheme.accentNames, { prefs.accent }) {
                prefs.accent = it; requireActivity().recreate()
            }
        }
    }

    // ------------------------------------------------------------------ building blocks

    private class Card(val view: LinearLayout) { var rows = 0 }

    private fun section(title: String, rows: Card.() -> Unit) {
        val ctx = requireContext()
        b.content.addView(TextView(ctx).apply {
            text = title
            textSize = 12f
            typeface = ResourcesCompat.getFont(ctx, R.font.inter_semibold)
            setTextColor(AppTheme.color(ctx, R.attr.ppMuted))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = (12 * dp).toInt(); bottomMargin = (6 * dp).toInt()
            }
        })
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_surface_r14)
            setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
        }
        b.content.addView(card)
        Card(card).rows()
    }

    /** A 44 dp row with a hairline above every row but the first. */
    private fun Card.row(content: LinearLayout.() -> Unit, onClick: (() -> Unit)?): LinearLayout {
        val ctx = requireContext()
        if (rows++ > 0) view.addView(View(ctx).apply {
            setBackgroundColor(Color.parseColor("#2A2A2F"))
            layoutParams = LinearLayout.LayoutParams(-1, 1.coerceAtLeast((1 * dp).toInt()))
        })
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (44 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(-1, (44 * dp).toInt())
            if (onClick != null) {
                val tv = android.util.TypedValue()
                ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                setBackgroundResource(tv.resourceId)
                setOnClickListener { onClick() }
            }
            content()
        }
        view.addView(row)
        return row
    }

    private fun LinearLayout.label(text: String) {
        addView(TextView(context).apply {
            this.text = text
            textSize = 14f
            typeface = ResourcesCompat.getFont(context, R.font.inter_medium)
            setTextColor(context.getColor(R.color.text))
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
    }

    private fun Card.toggle(text: String, get: () -> Boolean, set: (Boolean) -> Unit) {
        lateinit var sw: PillSwitch
        val row = row({
            label(text)
            sw = PillSwitch(context).also { it.setCheckedNow(get()) }
            addView(sw)
        }) {
            set(!get()); sw.isChecked = get()
        }
        row.contentDescription = text
    }

    private fun Card.value(text: String, options: List<String>, get: () -> Int, set: (Int) -> Unit) {
        lateinit var valueView: TextView
        row({
            label(text)
            valueView = TextView(context).apply {
                textSize = 14f
                setTextColor(context.getColor(R.color.text_soft))
                maxLines = 1
                this.text = options.getOrElse(get()) { options.first() }
            }
            addView(valueView)
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_unfold)
                imageTintList = context.getColorStateList(R.color.muted)
                layoutParams = LinearLayout.LayoutParams((14 * dp).toInt(), (14 * dp).toInt()).apply {
                    marginStart = (8 * dp).toInt()
                }
            })
        }) {
            if (options.size <= 3) {
                val next = (get() + 1) % options.size
                set(next)
                valueView.text = options[next]
            } else {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(text)
                    .setSingleChoiceItems(options.toTypedArray(), get()) { d, i ->
                        set(i); valueView.text = options[i]; d.dismiss()
                    }.show()
            }
        }
    }

    /** A row that opens another screen. */
    private fun Card.action(text: String, onClick: () -> Unit) {
        row({
            label(text)
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_chevron_down)
                rotation = -90f
                imageTintList = context.getColorStateList(R.color.muted)
                layoutParams = LinearLayout.LayoutParams((18 * dp).toInt(), (18 * dp).toInt())
            })
        }, onClick)
    }

    private fun Card.chips(text: String, items: List<Triple<String, () -> Boolean, (Boolean) -> Unit>>) {
        row({
            label(text)
            items.forEach { (name, get, set) ->
                val chip = TextView(context).apply {
                    this.text = name
                    textSize = 12f
                    typeface = ResourcesCompat.getFont(context, R.font.inter_semibold)
                    setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = (6 * dp).toInt() }
                }
                fun paint() {
                    val on = get()
                    chip.background = GradientDrawable().apply {
                        cornerRadius = 14 * dp
                        setColor(if (on) AppTheme.color(context, R.attr.ppAccent) else Color.parseColor("#2A2A2F"))
                    }
                    chip.setTextColor(if (on) AppTheme.color(context, R.attr.ppOnAccent) else context.getColor(R.color.text_soft))
                    chip.contentDescription = "$name swipe ${if (on) "on" else "off"}"
                }
                paint()
                chip.minHeight = (32 * dp).toInt()
                chip.gravity = Gravity.CENTER
                chip.setOnClickListener { set(!get()); paint() }
                addView(chip)
            }
        }, null)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _b = null
    }

    companion object {
        /** Name shown, libVLC language codes. */
        val SUB_LANGUAGES = listOf(
            "English" to "eng,en", "Hindi" to "hin,hi", "Spanish" to "spa,es", "French" to "fre,fra,fr",
            "German" to "ger,deu,de", "Arabic" to "ara,ar", "Bengali" to "ben,bn", "Tamil" to "tam,ta",
            "Telugu" to "tel,te", "Japanese" to "jpn,ja", "Korean" to "kor,ko", "Chinese" to "chi,zho,zh",
        )
    }
}
