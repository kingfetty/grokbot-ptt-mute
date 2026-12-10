# GrokBot PTT Mute

Push-to-talk for the **Grok Bot** Android app's voice chat. Hold a button to talk, let go to mute.

> **Unofficial.** This project is not affiliated with, endorsed by, or sponsored by xAI. "Grok" is a
> trademark of its owner. It works by pressing Grok Bot's on-screen **Mute/Unmute** button for you
> through Android's accessibility APIs, so it can break whenever the Grok app changes its UI.
> Use at your own risk.

While you **hold** a trigger, an Android AccessibilityService taps Grok's **Unmute** control; when you
**release**, it taps **Mute**. It only acts inside an already-open Grok Bot voice chat
(package `ai.x.grok.bot`); everywhere else your buttons behave normally.

| Trigger | Hold / release | Setup |
|---|---|---|
| **Volume key** (Up, Down or either) | yes | accessibility service only |
| **Floating on-screen button** | yes | accessibility service only |
| **Power button** (via Shizuku) | yes (real key down/up) | Shizuku running; restart after every reboot |

Kotlin + Jetpack Compose (Material 3). Package `com.kingfetty.grokptt`, Android 8.0+ (minSdk 26).

## Download

Get **`GrokBotPTTMute-debug.apk`** from the
[latest release](https://github.com/kingfetty/grokbot-ptt-mute/releases/latest).
(It is a debug-signed build. You can also [build it yourself](#build-from-source).)

## Install (sideload)

```bash
adb install -r GrokBotPTTMute-debug.apk
```

or copy the APK to the phone, open it, and allow "Install unknown apps" for your file manager.

## Enable

1. Open **GrokBot PTT Mute** and tap **Accessibility settings**, then turn on *GrokBot PTT Mute*.
2. **Android 13+ "Restricted setting":** sideloaded apps cannot enable accessibility services until you
   allow it. If the toggle is greyed out: *Settings > Apps > GrokBot PTT Mute > ⋮ (top right) >
   Allow restricted settings*, confirm, go back and enable the service.
3. Optional: **Start status notification**. It is a silent, low-priority notification that keeps the app
   alive and shows live state (voice chat detected, Muted / Unmuted, trigger status).
4. Open Grok Bot, start a voice chat, and mute yourself once. Hold your trigger to talk; release to mute.

Default trigger is **Volume Down** (changeable in the app). Settings include: key choice, release delay
(default 150 ms, so the last word isn't clipped), click debounce, haptics, overlay options, and
**Lock volume while PTT is held** (default on).

## How it works

* The accessibility service has no `packageNames` restriction (key filtering has to work while Grok is
  in front), but it only reads windows of `ai.x.grok.bot`. It reads nothing else, records no audio, and
  sends nothing off the device. There is no network permission.
* It acts only when Grok's voice UI is on screen ("Hang up", "Voice chat", "Mute"/"Unmute", or the
  `voice-call-island-*` view ids). Otherwise key presses pass through untouched.
* Control lookup order: exact text, exact content description, optional configured view id, then a
  "contains" match that never lets "Mute" match "Unmute". Click = `ACTION_CLICK` on the node or its nearest
  clickable ancestor, falling back to a gesture tap at its centre.
* Click logic is state-aware: if only "Mute" is visible you are already unmuted, so pressing to talk does
  nothing (and vice versa).
* Volume-key handling answers instantly from state cached from accessibility events (Android only waits
  about 500 ms for an accessibility service's verdict) and consumes the key-down, all repeats and the
  key-up as one unit. The tap happens asynchronously afterwards.
* **Lock volume while PTT is held**: snapshots the VOICE_CALL and MUSIC stream volumes when you press and
  restores them on release (or immediately if they change mid-hold), as a safety net for phones whose
  firmware adjusts volume before accessibility filtering. It needs no extra permission.
* The floating button uses `TYPE_ACCESSIBILITY_OVERLAY`, so it does **not** need the "Display over other
  apps" (`SYSTEM_ALERT_WINDOW`) permission. Hold the round button to talk; drag the small grip above it to move it.

## Power button PTT (Shizuku)

`KEYCODE_POWER` never reaches an AccessibilityService. On Android 12 to 15,
`PhoneWindowManager.interceptKeyBeforeQueueing` clears `ACTION_PASS_TO_USER` for the power key, and
`AccessibilityInputFilter` skips events without `FLAG_PASS_TO_USER`. To get true hold/release, the app uses
[Shizuku](https://shizuku.rikka.app/) to run `getevent -ql` with shell privileges and reads
`KEY_POWER DOWN/UP` events. It only *observes*: the system still handles power normally, so a long-press
can still launch your default assistant.

| Option | Works? | Hold + release | Power long-press still opens the assistant |
|---|---|---|---|
| Accessibility `onKeyEvent` | no | - | yes |
| `SCREEN_ON/OFF` broadcasts | short presses only | no | yes |
| Be the default assistant | start only | no release | no |
| **Shizuku + getevent** | **yes** | **yes** | **yes** |
| Root | yes | yes | yes |

Setup:

1. Install **Shizuku** (Play Store or <https://shizuku.rikka.app/download/>).
2. Enable *Developer options > Wireless debugging* (Wi-Fi needed). In Shizuku choose
   **Start via Wireless debugging**, pair using the code in the Wireless debugging screen, then Start.
3. In GrokBot PTT Mute set Trigger to **Power button (Shizuku)**, tap **Grant Shizuku**, allow.
   Status should read "Listening for power key".
4. After each reboot start Shizuku again (no re-pairing needed). Without Shizuku, the volume key
   fallback (on by default) and the overlay still work.

Tradeoffs to know about:

* A long-press (~500 ms) launches the default assistant. Inside an existing voice chat this may bring
  Grok forward, start a new session, or reset the voice screen. Test it; if it disrupts your call, set the
  power long-press to "Power menu" in system settings or use the volume key / overlay.
* A short press (under ~500 ms) turns the screen off. Hold, don't tap. "Press delay before unmute"
  lets you require a minimum hold.
* Double-press (camera), 5x press (Emergency SOS) and very long holds (power menu, forced restart) still
  fire. "Auto-mute after max hold" (default 60 s) mutes if no release is seen.
* Presses while the screen is off are ignored by default.
* Some phones report the power key differently; check the in-app log for `KEY_POWER DOWN (getevent)`.

## Troubleshooting: tune labels with "Dump Grok UI"

Grok's labels can change between app versions. Defaults: "Mute" (shown while unmuted), "Unmute"
(shown while muted), markers "Hang up" / "Voice chat", ids `voice-call-island-tap` /
`voice-call-island-grabber`.

If nothing happens:

1. Look at **Recent log** in the app (also `adb logcat -s GrokPTT`). It says why a key was or wasn't
   consumed, whether a control was found, and volumes before/after.
2. Run **Dump Grok UI in 5 s** in the app, then switch to the Grok voice chat. Alternatives: the
   notification's *Dump Grok UI* action, or
   `adb shell am broadcast -a com.kingfetty.grokptt.action.DUMP_UI --el delayMs 0`.
3. The dump (class, text, contentDescription, view id, clickable, bounds per node) is written to
   `Android/data/com.kingfetty.grokptt/files/dumps/grok-ui-*.txt`
   (`adb pull /sdcard/Android/data/com.kingfetty.grokptt/files/dumps/`), and to logcat.
4. Put the right strings into *Grok UI matching* in the app (labels, optional view ids, markers).

Other tips:

* Switch greyed out in Accessibility settings: allow restricted settings (see Enable).
* Volume still moves: confirm "Lock volume while PTT is held" is on and check the log for
  `NOT consumed` lines (voice UI not detected) or `Volume restored` lines.
* Service stops after a while: start the status notification and exclude the app from battery optimisation.

## Limitations

* Volume-key capture works only with the screen on and unlocked; nothing works on the lock screen.
* Labels or view ids may change with Grok app updates; re-run the dump and adjust.
* Some UIs ignore `ACTION_CLICK`; the tap fallback needs the control visible on screen.
* The power trigger needs Shizuku (no root assumed) and a restart after each reboot.
* Starting or ending the voice session is out of scope.

## Build from source

Requirements: JDK 17, Android SDK (platform 35, build-tools 35.0.0).

```bash
git clone https://github.com/kingfetty/grokbot-ptt-mute.git
cd grokbot-ptt-mute
echo "sdk.dir=$ANDROID_HOME" > local.properties     # path to your Android SDK
./scripts/fetch-gradle-wrapper.sh                      # downloads + verifies gradle-wrapper.jar (binary not in repo)
./gradlew assembleDebug                                # app/build/outputs/apk/debug/app-debug.apk
./gradlew lint
```

`gradle.properties` is tuned for low-RAM machines (1.5 GB heap, no daemon, in-process Kotlin compiler).
Versions: Gradle 8.11.1, AGP 8.7.3, Kotlin 2.0.21 (Compose compiler plugin), Compose BOM 2024.12.01,
Shizuku API 13.1.5.

If `./gradlew` is not executable after cloning: `chmod +x gradlew`.

## Project layout

```
app/src/main/java/com/kingfetty/grokptt/
  PttAccessibilityService.kt  key filtering (cached, instant), power/overlay entry points, click logic, UI dump
  GrokUi.kt                   view-tree matching, voice-screen detection
  VolumeGuard.kt              volume snapshot/restore while a key is held
  OverlayController.kt        floating PTT button (TYPE_ACCESSIBILITY_OVERLAY)
  PowerKeyMonitor.kt          Shizuku status/permission, binds the power-key user service
  PowerKeyUserService.kt      runs `getevent -ql` as shell uid, forwards KEY_POWER DOWN/UP
  PttForegroundService.kt     foreground service + live notification
  PttPrefs.kt / PttState.kt   settings, live state, rolling log
  MainActivity.kt             Compose UI
app/src/main/aidl/            IPowerKeyService / IPowerKeyCallback
```

## License

[MIT](LICENSE) (c) 2026 Eric Fetty
