# GrokBot PTT Mute

Sideloadable Android helper that adds **push-to-talk** to an already-open **Grok Bot** voice chat
(`ai.x.grok.bot`). While you **hold** a trigger, an AccessibilityService clicks Grok's on-screen
**Unmute** control; when you **release**, it clicks **Mute**.

Triggers:

| Trigger | Hold/release | Setup |
|---|---|---|
| **Power button (Shizuku)** | yes, real DOWN/UP from `/dev/input` | Shizuku running (wireless debugging), re-start after each reboot |
| **Volume key** (Up / Down / either) | yes, via `AccessibilityService.onKeyEvent` | accessibility service only |
| **Floating overlay button** | yes, press-and-hold | accessibility service only |

Kotlin, Jetpack Compose (Material 3). Package `com.kingfetty.grokptt`, minSdk 26, target/compile 35.

## How it works

* `PttAccessibilityService` (flags `flagRequestFilterKeyEvents`, `flagReportViewIds`,
  `flagRetrieveInteractiveWindows`; `canRetrieveWindowContent`, `canRequestFilterKeyEvents`,
  `canPerformGestures`; **no `packageNames` restriction**, so keys can be filtered while Grok is in
  front). Node lookups only look at windows whose package is `ai.x.grok.bot`.
* It only acts when Grok's **voice UI is visible**: a node labelled "Hang up", "Voice chat", "Mute"
  or "Unmute", or a view id ending in `voice-call-island-tap` / `voice-call-island-grabber`.
  Otherwise volume keys pass through untouched.
* Control lookup order: exact **text** (via `findAccessibilityNodeInfosByText` + exact filter), exact
  **contentDescription**, optional configured **view id** (suffix match, so RN testIDs work with or
  without a package prefix), then a "contains" match that never lets "Mute" match "Unmute".
* Click = `ACTION_CLICK` on the node or nearest clickable ancestor; fallback is a `dispatchGesture`
  tap at the node's centre.
* State-aware: on press, if only "Mute" is visible (already unmuted) nothing is clicked; on release,
  if only "Unmute" is visible nothing is clicked (with short retries, since the label may lag).
  A single toggle whose label flips is handled naturally.
* Release delay (default 150 ms) avoids clipping your last word; debounce (default 150 ms) between
  clicks. Re-pressing during the release delay just keeps you unmuted.
* Optional "tap the voice island if Mute/Unmute are not visible" fallback (off by default) - tapping
  the island may expand the voice panel so the buttons appear.
* `PttForegroundService` (type `specialUse`) shows a silent, low-priority notification with live
  state: voice chat detected / not detected, Muted / Unmuted, trigger status, plus "Dump Grok UI"
  and "Stop" actions. It just keeps the process alive; keys are still handled by the accessibility
  service (a plain service cannot see hardware keys).
* Floating button uses `TYPE_ACCESSIBILITY_OVERLAY`, so **no `SYSTEM_ALERT_WINDOW`** ("display over
  other apps") permission is needed. Hold the round button to talk, drag the grip above it to move.
* Settings live in SharedPreferences and are exposed as a StateFlow; service state is a StateFlow
  the UI and notification observe. Log lines go to logcat tag **`GrokPTT`** and a 200-line rolling
  log shown in the app.

## Build

Requirements: JDK 17, Android SDK (platform 35, build-tools 35.0.0). On the build box:

```bash
source ~/opt/android-env.sh        # JAVA_HOME, ANDROID_HOME, PATH
cd /workspace/grokbot-ptt-mute
./gradlew assembleDebug            # -> app/build/outputs/apk/debug/app-debug.apk
./gradlew lint                     # report: app/build/reports/lint-results-debug.html
```

`gradle.properties` is tuned for low RAM (1.5 GB heap, no daemon, in-process Kotlin compiler,
2 workers). A copy of the debug APK is placed in `dist/GrokBotPTTMute-debug.apk`.

Versions: Gradle 8.11.1, AGP 8.7.3, Kotlin 2.0.21 (+ Compose compiler plugin), Compose BOM
2024.12.01, Shizuku API 13.1.5.

## Install (sideload)

```bash
adb install -r dist/GrokBotPTTMute-debug.apk
```

Or copy the APK to the phone and open it (allow "Install unknown apps" for your file manager).

## Enable

1. Open **GrokBot PTT Mute** > **Accessibility settings** > *GrokBot PTT Mute* > turn on.
2. **Android 13+ "Restricted setting"**: sideloaded apps can't enable accessibility services until
   you allow it. If the toggle is greyed out: *Settings > Apps > GrokBot PTT Mute > ⋮ (top right) >
   Allow restricted settings*, confirm, then go back and enable the service.
3. Optional: **Start status notification** (grants POST_NOTIFICATIONS on 13+).
4. Open Grok Bot, start a voice chat, mute yourself, then hold the trigger to talk.

## Tuning labels with the UI dump

Grok's labels can change between app versions. The defaults (observed on the live voice screen):
"Mute" (shown while unmuted), "Unmute" (shown while muted), markers "Hang up", "Voice chat",
island ids `voice-call-island-tap`, `voice-call-island-grabber`.

To see what your version exposes:

* In the app: **Dump Grok UI in 5 s**, then switch to the Grok voice chat, or
* notification action **Dump Grok UI** (1.5 s delay), or
* `adb shell am broadcast -a com.kingfetty.grokptt.action.DUMP_UI --el delayMs 0`

The dump (class, text, contentDescription, viewIdResourceName, clickable, bounds per node) is
written to `Android/data/com.kingfetty.grokptt/files/dumps/grok-ui-*.txt` and logcat:

```bash
adb logcat -s GrokPTT
adb pull /sdcard/Android/data/com.kingfetty.grokptt/files/dumps/
```

Put the right strings into *Grok UI matching* (labels, optional view ids, markers).

## Power button PTT (Shizuku)

### Why Shizuku

`KEYCODE_POWER` never reaches `AccessibilityService.onKeyEvent` on Android 12-15. In AOSP,
`PhoneWindowManager.interceptKeyBeforeQueueing()` handles `case KeyEvent.KEYCODE_POWER` with
`result &= ~ACTION_PASS_TO_USER;` (android12-release through android15-release), and
`AccessibilityInputFilter.onInputEvent()` skips any event whose policy flags lack
`FLAG_PASS_TO_USER` ("Not processing event"), so the accessibility `KeyboardInterceptor` never sees
it. The app still logs any `KEYCODE_POWER` it receives in `onKeyEvent` as "Unexpected", so a phone
test can confirm.

Options considered:

| Option | Works? | Hold + release? | Long-press still opens Grok? | Setup pain |
|---|---|---|---|---|
| a) Accessibility `onKeyEvent` | No (power filtered before a11y, see above) | - | yes | none |
| b) `SCREEN_ON/OFF` broadcasts | Only short presses (screen toggles) | No | yes | low |
| c) Be the default assistant (VoiceInteractionService / ACTION_ASSIST) | Start signal only | No release event | **No**, takes the role from Grok | medium |
| d) **Shizuku + `getevent -ql`** | **Yes** (shell uid can read `/dev/input`) | **Yes**, true DOWN/UP | **Yes**, the system still handles power normally | Shizuku must be started via Wireless debugging after every reboot |
| e) Root (`getevent` as root, or Xposed hook) | Yes | Yes | yes | requires root; not assumed |

Implemented: **(d)**. A Shizuku *UserService* (`PowerKeyUserService`, runs as shell uid 2000)
runs `getevent -ql` and forwards lines matching `EV_KEY KEY_POWER DOWN|UP` from any input device
over AIDL to the app, which drives the same unmute/mute logic. getevent only *observes*; it does not
consume the key, so the system's normal power behaviour still happens.

### Setup

1. Install **Shizuku** (Play Store or https://shizuku.rikka.app/download/).
2. Enable *Developer options* > **Wireless debugging** (needs Wi-Fi). In Shizuku tap
   **Start via Wireless debugging**, pair with the code shown in the Wireless debugging screen
   (Shizuku's notification takes the pairing code), then Start.
3. In GrokBot PTT Mute: Trigger = **Power button (Shizuku)** > **Grant Shizuku** > Allow.
   Status should read "Listening for power key".
4. After every reboot, start Shizuku again (step 2, no re-pairing). Without Shizuku running the app
   falls back to the volume key (if "Also use volume key as fallback" is on) and the overlay.

### Gotchas to verify on the phone

* **Long-press power ≈ 500 ms launches the default assistant (Grok Bot).** If Grok is already in a
  voice chat this may bring it to the front, open a *new* assistant session, or reset/close the
  voice screen. Check what Grok does. If it disrupts the call, options: change the power long-press
  to "Power menu" in system settings (Grok assistant stops being launched by power), or use the
  volume key / overlay instead.
* **A short press (<~500 ms) turns the screen off.** Quick taps will lock the phone. Hold, don't tap.
  "Press delay before unmute" (default 0) lets a press shorter than N ms do nothing.
* **Presses while the screen is off** (waking the phone) are ignored by default
  ("Ignore power presses that wake the screen"). With the screen off/locked Grok's UI isn't on
  screen anyway, so nothing would be clicked.
* **Very long holds**: some OEMs trigger the power menu, emergency SOS, or a forced restart
  (~10+ s). "Auto-mute after max hold" (default 60 s) mutes if no release is seen.
* **Gesture conflicts**: double-press power (camera) and 5x press (Emergency SOS) still fire.
* The voice-UI check happens at press time; if the assistant launch changes the screen mid-hold,
  the release still tries to press Mute (state-aware).
* `getevent` sees *all* input devices; on some phones the power key is reported as `KEY_WAKEUP` or
  via a different device - check the log for "KEY_POWER DOWN (getevent)" lines.

## Limitations

* Volume key filtering only works with the **screen on and unlocked**; nothing works on the lock
  screen, and keys reach the service only while it is enabled.
* Labels/ids may change with Grok app updates; re-run the dump and adjust.
* Some apps ignore `ACTION_CLICK`; the gesture-tap fallback needs the control to be on screen.
* Power trigger requires Shizuku (no root assumed) and must be restarted after each reboot.
* Out of scope: starting/stopping the voice session, Play Store release.
* Privacy: the service only reads `ai.x.grok.bot` windows, records no audio, and sends nothing off
  the device.

## Project layout

```
app/src/main/java/com/kingfetty/grokptt/
  PttAccessibilityService.kt  key filtering, power/overlay entry points, click logic, UI dump
  GrokUi.kt                   view-tree matching, voice-screen detection, dump formatting
  OverlayController.kt        TYPE_ACCESSIBILITY_OVERLAY floating PTT button
  PowerKeyMonitor.kt          Shizuku status/permission, binds the power-key user service
  PowerKeyUserService.kt      runs `getevent -ql` as shell uid, forwards KEY_POWER DOWN/UP
  PttForegroundService.kt     specialUse foreground service + live notification
  PttPrefs.kt / PttState.kt   settings (SharedPreferences+StateFlow), live state, rolling log
  MainActivity.kt             Compose UI
app/src/main/aidl/...         IPowerKeyService / IPowerKeyCallback
app/src/main/res/xml/ptt_accessibility_service.xml
```
