# SeizureGuard for Android

> ## ⚠️ UNTESTED ON REAL HARDWARE
>
> This builds cleanly and its detection core passes 13 synthetic-trace unit tests,
> but it has **never run on a physical phone**. Thresholds are tuned against
> generated signals, not real accelerometer data from a real body.
>
> **Do not rely on this as a safety device.** It is published as work-in-progress.
> See [Limitations](#limitations--read-these) before doing anything with it.

Phone-based seizure and fall detection that alerts a caregiver over Telegram.
Android port of the iOS + Apple Watch original, written because the move to a
Pixel 9 Pro XL running GrapheneOS retires the watch.

Package `dev.randylahey.seizureguard` · minSdk 29 · targetSdk 35 · Kotlin + Compose.

---

## What it does

1. A foreground service samples the accelerometer at 50 Hz, continuously.
2. The detector looks for two patterns: **rhythmic shaking in the 3–8 Hz
   tonic-clonic band**, and **a hard impact followed by stillness**.
3. On a detection, a full-screen countdown appears over the lock screen with an
   alarm and vibration. A large CANCEL button dismisses it.
4. If the countdown isn't cancelled, a Telegram message with location goes to the
   configured chat — by default the BarbClaw bot → Melissa.
5. A panic button runs the same flow on demand.

Failed sends are retried with backoff, then queued and retried again on the next
service start. A send that ultimately fails raises a persistent, loud
notification, because a safety system that fails silently is worse than none.

---

## Architecture

| File | Role |
|---|---|
| `detect/SeizureDetector.kt` | Pure Kotlin, zero Android imports. All detection logic. Unit-tested on the JVM. |
| `service/MonitorService.kt` | Foreground service: sensors, wake lock, countdown, alarm, alerting. Owns all state. |
| `service/LocationTracker.kt` | AOSP `LocationManager` only — deliberately not `FusedLocationProviderClient`. |
| `service/BootReceiver.kt` | Resumes monitoring after reboot or app update. |
| `alert/AlertActivity.kt` | The countdown screen. Display only — the service owns the timer. |
| `alert/AlertMessage.kt` | Telegram message text. |
| `net/TelegramClient.kt` | `HttpURLConnection` + retry ladder. No HTTP library. |
| `ui/MainActivity.kt` | Status, setup checklist, live sensor readout, settings, first-aid card. |

Two design rules drove this:

- **The service owns the safety path, not the UI.** Killing the app from recents
  mid-countdown does not cancel the alert.
- **No Google Play services anywhere.** Location is framework-only and the whole
  app runs in a GrapheneOS profile with Play absent.

---

## Two bugs inherited from the iOS version, both fixed here

Worth recording, because both meant the original was less capable than it looked.

**1. Frequency was measured on the acceleration magnitude, which rectifies it.**
Magnitude peaks on *both* halves of an oscillation, so a genuine 5 Hz tremor
measures as ~10 Hz and falls straight outside the 3–8 Hz band. Synthetic 3–7 Hz
traces fire nothing at all against the original algorithm. This version estimates
gravity with a per-axis low-pass (~0.8 Hz corner), subtracts it, picks the axis
carrying the most energy, and measures amplitude and frequency on that *signed*
axis. No rectification, so the frequency is the real one.

**2. A pending fall suppressed seizure detection.** Convulsive shaking easily
exceeds the 3 g impact threshold, so the first violent jerk armed a pending fall
and `return`ed early — blocking seizure analysis for as long as the seizure
lasted. The detector could never report the thing it exists to report. The two
detectors now run in parallel.

---

## Detection thresholds

| Parameter | Default | Meaning |
|---|---|---|
| `seizureVariance` | 1.5 g² | Energy floor on the dominant linear axis |
| `seizureFreqMin/Max` | 3–8 Hz | Tonic-clonic band |
| `seizureWindowSeconds` | 3.0 s | Analysis window |
| `confirmations` | 3 | Consecutive qualifying windows (~0.6 s) before firing |
| `fallImpactG` | 3.0 g | Total-magnitude spike counting as impact |
| `fallStillnessG` | 0.15 g | RMS linear acceleration counting as "not moving" |
| `fallSettleSeconds` | 0.4 s | Ignored after impact so the spike doesn't mask the stillness |
| `cooldownSeconds` | 60 s | Suppression after a detection |

Variance and impact are adjustable in the app. The **Live sensor** card shows
magnitude, variance, frequency and sample rate in real time — shake the phone the
way a seizure would and watch whether the numbers clear the thresholds. That's the
intended tuning loop on real hardware.

---

## Tests

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew :app:testDebugUnitTest
```

13 synthetic-trace tests, all passing. False-positive coverage is deliberately
heavier than false-negative coverage — an app that cries wolf during a car ride
gets uninstalled, and then it protects nobody.

Covered as **must not fire**: phone at rest, walking, jogging, rough-road driving,
12 Hz vibration, dropping the phone and picking it up, setting the phone down
firmly. Covered as **must fire**: 3.5/4/5/6/7 Hz shaking, hard fall then stillness.
Plus cooldown behaviour and cold-buffer safety.

---

## Build

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
./gradlew :app:assembleRelease
# -> app/build/outputs/apk/release/app-release.apk
```

Toolchain on the Mac: `openjdk@21` (brew), Gradle wrapper 8.11.1, Android SDK
command-line tools at `~/Library/Android/sdk`. No Android Studio required.

`secrets.properties` (gitignored) seeds the default bot token and chat ID so a
local build comes pre-configured. Without it the app just starts blank and asks
during setup — which is why the source is safe to publish.

⚠️ **Back up `seizureguard-release.jks`.** Android will refuse to update an
installed app signed with a different key. Lose it and the only path is uninstall
and reinstall, losing settings. It is gitignored; put a copy somewhere durable.

## Install

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

Then in the app, work down the **Setup** checklist:

1. Grant notifications + location.
2. **Ignore battery optimisation** — without this Android eventually kills
   monitoring, silently.
3. **Display over other apps** — lets the countdown appear instantly from the
   background rather than relying on the full-screen-intent fallback.
4. **Send test message** and confirm it lands in Melissa's Telegram.

Then press START MONITORING.

---

## Limitations — read these

**Untested on real hardware.** Everything here is verified by unit test and a
clean build. It has never run on a phone. Thresholds tuned against synthetic
traces will need adjusting against real ones.

**A phone is a worse sensor than a wrist.** The watch was strapped to a limb. A
phone only detects what reaches it, so it must be *on your body* — pocket,
waistband — to work at all. On a desk or nightstand it detects nothing.

**This does not cover nocturnal seizures.** That's the honest and serious gap:
sleep is when SUDEP risk concentrates, and it's exactly when the phone is not on
your body. Phone-based detection does not solve this. A bed/mattress sensor or a
dedicated medical alert device is the right tool, and this app is not a substitute
for one.

**Battery.** A partial wake lock keeps the CPU sampling with the screen off. It's
toggleable but on by default, because without it Android batches or drops samples
during deep sleep and detection becomes unreliable. Expect meaningful extra drain;
charge overnight.

**Not a medical device.** No regulatory clearance, no clinical validation. It is a
best-effort alerting aid.
