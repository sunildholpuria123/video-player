K=$1; A=$2; O=out/$K; mkdir -p $O; P=com.powerplayer.app.test
adb install -r -g app/build/outputs/apk/debug/*-$A-debug.apk; adb shell settings put global hide_error_dialogs 1; sleep 20
s(){ adb exec-out screencap -p > $O/$1.png; }
adb shell am start -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:$P; sleep 8; s info
adb shell input keyevent HOME; sleep 6; s home
if [ $K != tv ]; then Z=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); W=${Z%x*}; H=${Z#*x}; adb shell input swipe $((W/2)) $((H*85/100)) $((W/2)) $((H*20/100)) 300; sleep 5; s drawer; fi
adb shell am start -n $P/com.powerplayer.app.ui.MainActivity; sleep 1; s launch; sleep 6; s app
true
