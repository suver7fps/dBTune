# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

dBTune is a small Android app (Java, no Gradle) that replaces the "Disable absolute volume" developer option removed in Android 17. It attenuates audio in software so Bluetooth headphones stay at a fixed level while the phone controls loudness smoothly and below the lowest system volume step. User-facing text is in Russian.

## Build, install, verify

There is no Gradle, no test suite, and no linter. `build.sh` calls the SDK tools directly (aapt2 → javac `--release 17` → d8 → zipalign → apksigner with `~/.android/debug.keystore`) and writes `dBTune.apk`.

```bash
./build.sh
adb install -r dBTune.apk
adb shell pm grant com.local.absvolume android.permission.DUMP                    # volume; once per install, survives `install -r`
adb shell pm grant com.local.absvolume android.permission.WRITE_SECURE_SETTINGS   # Night Light
```

You can override the paths with `ANDROID_HOME`, `JAVA_HOME`, `BUILD_TOOLS` (default 37.0.0), and `PLATFORM` (default android-37.0). minSdk is 34 and targetSdk is 36.

On a device, check that it works with these:
- `adb logcat -d | grep AbsVolume` shows "attached to session N" for each player.
- `adb shell dumpsys media.audio_flinger` should list a `Dynamics Processing` effect under each player's session, not only under session 0.
- `adb shell dumpsys audio | grep AudioPlaybackConfiguration` shows the player sessions the service will target.
- `adb shell dumpsys color_display | head -4` shows the Night Light state and colour temperature that the system actually applies.

Releases: GitHub `suver7fps/dBTune`. The APK goes into a GitHub release (`gh release create vX.Y dBTune.apk`). It is not committed, see `.gitignore`.

## Architecture and non-obvious constraints

**Why the attenuation is per session.** No app can toggle absolute volume on Android 17. `persist.bluetooth.disableabsvol` is gone from the Bluetooth module. `bluetooth.avrcp.target.absolute_volume.enabled` exists, but `adb shell setprop` on it is denied, and the phone is not rooted. A global effect on session 0 attaches to the output mix, but on the Pixel music goes through the **spatializer** output thread, and there the session-0 effect produced no audible change. So `VolumeService` attaches a `DynamicsProcessing` (negative input gain) to **each player's audio session**. It finds the sessions by running `dumpsys audio` from the app (this needs the adb-granted `DUMP` permission) and matching `AudioPlaybackConfiguration … usage=USAGE_MEDIA|GAME|UNKNOWN … sessionId:N`. A rescan runs on every `AudioPlaybackCallback` (the configs passed to it are anonymized for ordinary apps, so `dumpsys` is still needed). The service also keeps a session-0 effect and listens for `ACTION_OPEN/CLOSE_AUDIO_EFFECT_CONTROL_SESSION`. If you change the package name `com.local.absvolume`, existing installs lose the DUMP grant.

**Pre-attaching to future sessions.** Instagram Reels and similar apps create a new audio session per clip and start playing 1–6 ms later, so attaching after the fact always lets a loud burst through. Session ids are handed out sequentially in steps of 8, so `scanSessions` also attaches to the next `AHEAD` ids. Things to preserve when you change it:
- Take the base id (`generateAudioSessionId()`) *before* the `dumpsys` snapshot, so any id above it cannot be missing from the snapshot by accident.
- Non-media sessions (calls, alarms, notifications) are detached as soon as a scan sees them. They can still be quiet for a moment if they got a pre-attached id.
- Sessions missing from the list are released only after `MISSING_GRACE_MS`: a player can own an id before it is listed.
- Don't stop reading the player list at the first non-matching line. It contains `(not logged)` entries, and stopping there hid every real player.

To check it, compare the "attached to session N" time in logcat with the `event:started` time of that player in `adb shell dumpsys audio`: the attach must come first.

**Unified volume scale.** The UI exposes one level from 0 to 1, which `VolumeService.toState`/`fromState` map to a pair (system `STREAM_MUSIC` step, attenuation in dB):
- the bottom `LOW` (30%) of the scale is system step 1 plus attenuation from `LOW_DB` (45 dB) down to 0;
- above that, the level runs continuously through steps 1…max, and the gap to the next step is filled with `(step − L) × STEP_DB` of attenuation (`STEP_DB` = 2 dB is an assumed loudness per system step). This hides the steps.

`setLevel` writes both halves. `level()` reconstructs the position from the current step and the stored attenuation. When you enable the mode, `setEnabled` re-normalizes the stored attenuation to this scale. Without the mode the sliders control only the system steps.

**State and communication.**
- SharedPreferences (`settings`: `enabled`, `atten_db`) is the source of truth. The activity and the service both read it through static helpers on `VolumeService`.
- During a drag, the activity calls the running service directly via the static `VolumeService.instance` (`refreshGain`). If the service isn't running, it starts the foreground service (`apply`).
- The service broadcasts `ACTION_STATE_CHANGED` (package-scoped). The activity also listens for `android.media.VOLUME_CHANGED_ACTION`, so the hardware volume keys keep the sliders in sync.
- The foreground service uses the `specialUse` type. `BootReceiver` restarts it when the mode is enabled.

**UI.**
- There are no layout XML files. `MainActivity` builds the views in code.
- The action bar is hidden in code: aapt2 doesn't resolve `Theme.DeviceDefault.DayNight.NoActionBar`.
- `ThickSlider` stores the finger *position* and converts it through a pluggable `Curve` to and from the *level*. `getValue`/`setValue` and the listener always work in levels.
- `Curves` holds the nonlinear mappings (log, piecewise "focus 20–30%", smooth "lens" built from a density table). Scrub mode slows the drag when the finger moves below the slider.
- All five slider variants are shown at once and stay in sync. The user chose to keep all of them.

**Night Light.** `NightLight` writes `Settings.Secure` `night_display_activated` and `night_display_color_temperature` directly (needs `WRITE_SECURE_SETTINGS`), and `ColorDisplayService` applies them at once. The slider's "warmth" 0..1 maps linearly from the framework's `config_nightDisplayColorTemperatureMax` (cold) to `…Min` (warm), read via `Resources.getSystem().getIdentifier`; the fallbacks are Pixel values 4082/2596 K. `MainActivity` keeps the card in sync with the quick-settings tile through a `ContentObserver` on both keys. Without the permission the buttons and slider are disabled and the card shows the adb command. The whole screen, Night Light card included, is meant to fit without scrolling on a ~1050 dp tall display; check a screenshot after layout changes.

**Icons.**
- The adaptive launcher icon (`res/mipmap-anydpi-v26`) uses vector foreground, background and monochrome layers. The monochrome and notification icons (`ic_stat`) cut the bars out of the fill with `evenOdd`.
- `docs/icon.svg` (used by the README) is a hand-kept copy of the same design. Update both together.
