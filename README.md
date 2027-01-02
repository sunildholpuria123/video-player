# Dhoon Player

A video and music player for Android, written in Kotlin. Video uses **ExoPlayer (Media3)** first and falls back to **libVLC 3.7** automatically, so it handles almost every format; music uses libVLC:

- **Video:** MKV, MP4, AVI, MOV, WebM, FLV, WMV, TS/M2TS, RMVB, 3GP, VOB — H.264, HEVC, AV1, VP8/9, MPEG-2/4, DivX/Xvid
- **Audio:** MP3, AAC, FLAC, ALAC, APE, OPUS, Vorbis, WMA, AC3/E-AC3, DTS, TrueHD, WAV
- **Streams:** HTTP(S), HLS, DASH, RTSP, RTMP, UDP/RTP, MMS

## Playback engines

- **Auto (default):** common formats and streams (MP4, MKV, WebM, MOV, TS, HLS, DASH) play with ExoPlayer; AVI, WMV, FLV, RMVB, VOB, MPG and RTMP/RTSP/UDP/MMS streams go straight to VLC.
- If ExoPlayer errors, or can't decode the sound or picture (e.g. DTS/AC3 audio), the video switches to VLC at the same position.
- Settings › Playback engine: Auto / VLC / ExoPlayer. The player's More menu can switch the engine for the current video.

## Features

- **Video library**: folder chips, Continue watching, sort, search, long-press multi-select (share, details, delete)
- **Duplicate finder** (Settings › Storage): groups files whose titles match, ignoring copy marks like “(1)” or “- Copy”, keeps the best-quality copy and deletes the rest
- **Video player**: swipe for brightness / volume (boost to 200%) / seek, double-tap skip, pinch to zoom, lock, rotate, picture-in-picture, aspect modes, speed 0.25×–4×
- **Tracks panel**: audio track, subtitle track, load external subtitles (SRT, ASS, VTT…), audio and subtitle delay (moves the video to VLC, as ExoPlayer can't shift them)
- **Music**: songs, albums, artists, folders, playlists and favourites; background playback with a notification and lock-screen controls; equalizer presets, sleep timer, shuffle/repeat
- **Continue listening**: the last queue, song and position come back, paused, when the app is opened again
- **Hold volume up / down** while music plays: next / previous song (Settings › Gestures); a tap still changes the volume
- **Streams**: open any network link, recent links
- **Android TV and boxes**: home-screen banner, side menu, larger text, wide season pictures, full remote control. Player: Left/Right skip, OK play/pause, Up/Down controls, Menu options, media keys. Library: Back, Menu or Left jumps to the tabs
- **Season backgrounds**: 24 animated scenes behind the library, six per season (winter Dec–Feb, summer Mar–May, monsoon Jun–Sep, post-monsoon Oct–Nov). The season follows the date and the scene changes daily; still picture with battery saver or animations off
- **Settings**: season backgrounds, hardware decoding, resume, background play, subtitle size and language, volume boost limit, swipe gestures, double-tap skip, Dark / Pure black theme, accent colour

## Requirements

- Android 7.0 (API 24) or newer; targets Android 17 (API 37)
- Builds with Android Gradle Plugin 8.13, Gradle 8.13, Kotlin 2.2, JDK 17

## Build

```
./gradlew assembleDebug
```

APKs are split per CPU type in `app/build/outputs/apk/debug/` (use `arm64-v8a` for most phones).

## Testing interruptions

`focustest/` is a small helper app (not shipped) that grabs audio focus like a phone call, a
notification sound or another music app, so background playback can be checked from a computer:

```
adb install focustest/build/outputs/apk/debug/focustest-debug.apk
adb shell am start -n com.powerplayer.focustest/.FocusActivity --es mode call --ei seconds 10
# mode: call (pause, then resume) · duck (lower volume) · music (pause and stay paused)
```

## Licences

libVLC is LGPL 2.1+. Inter and Space Grotesk fonts are SIL Open Font License.
