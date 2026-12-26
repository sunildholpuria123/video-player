package com.powerplayer.focustest

import android.app.Activity
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * am start -n com.powerplayer.focustest/.FocusActivity --es mode call|duck|music --ei seconds 8
 * call  = AUDIOFOCUS_GAIN_TRANSIENT with voice-call usage (what a phone call does)
 * duck  = AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK (what a notification sound does)
 * music = AUDIOFOCUS_GAIN (another music app starting)
 */
class FocusActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = intent.getStringExtra("mode") ?: "call"
        val seconds = intent.getIntExtra("seconds", 8)
        val am = getSystemService(AudioManager::class.java)
        val (gain, usage) = when (mode) {
            "duck" -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK to AudioAttributes.USAGE_NOTIFICATION
            "music" -> AudioManager.AUDIOFOCUS_GAIN to AudioAttributes.USAGE_MEDIA
            else -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT to AudioAttributes.USAGE_VOICE_COMMUNICATION
        }
        val req = AudioFocusRequest.Builder(gain)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(usage).build())
            .build()
        val r = am.requestAudioFocus(req)
        Log.i("FocusTest", "mode=$mode request=$r holding ${seconds}s")
        moveTaskToBack(true)
        Handler(Looper.getMainLooper()).postDelayed({
            am.abandonAudioFocusRequest(req)
            Log.i("FocusTest", "mode=$mode released")
            finish()
        }, seconds * 1000L)
    }
}
