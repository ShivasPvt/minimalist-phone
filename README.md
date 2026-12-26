# minimalist-phone

Turn an Android phone into a quiet, minimal, privacy-tight device. Built and tested on a
Realme Narzo (Realme UI, Android 16).

Four parts:

1. **Minimal launcher**: a black, text-only home screen that asks for **zero permissions**.
2. **Dot Clock lock screen**: a dot-matrix live wallpaper, built into the same app.
3. **Debloat**: removes Realme ads, tracking and duplicate apps over adb. Every removal can be undone.
4. **Security checklist**: phone settings to apply by hand.

---

## 1. Minimal launcher

- A thin clock (tap it to open alarms), the date and up to 8 pinned apps, shown as text.
- Swipe up for an alphabetical app list with search. If only one app matches what you type, it opens straight away.
- Swipe down or press Back to return home.
- Long-press an app to pin it, hide it or open its App info.
- Long-press a pinned app to move it up or down or remove it from home.
- Long-press empty space to unhide apps or change the default home app.

**Privacy and security**

- There is no `<uses-permission>` in the manifest, so the app has no internet, storage, contacts or location access.
- It sees other apps only through a `<queries>` entry for launcher icons, not `QUERY_ALL_PACKAGES`.
- `allowBackup="false"` and `usesCleartextTraffic="false"` are set.
- The search box turns off keyboard suggestions and personalized learning.
- The only data it keeps is your pinned and hidden app lists, stored in the app's private storage.

### Build (Windows, no Gradle)

You need:

- A JDK 17 or newer on `PATH`
- Android `build-tools` (36.x) and `platforms;android-36` in `%USERPROFILE%\android-sdk\`. Unzip them from
  `https://dl.google.com/android/repository/` (see `repository2-3.xml` for file names).
- `platform-tools` (adb)

Then build:

```powershell
.\build.ps1
```

This produces `MinimalLauncher.apk`. The first build creates a signing key in `keystore\`, which git ignores.
**Back up that folder and keep it private.** Updates must be signed with the same key.

### Install and set as home

```powershell
adb install -r MinimalLauncher.apk
adb shell cmd package set-home-activity com.minimal.launcher/.MainActivity
```

If the install fails with `INSTALL_FAILED_VERIFICATION_FAILURE`, keep the phone unlocked, retry, and tap
**Install anyway** if a Play Protect pop-up appears.

---

## 2. Dot Clock lock screen

A live wallpaper (`DotClockWallpaper`) with a "stacked" layout:

- Huge dot-matrix hours above minutes, left-aligned on an LED-style grid. Lit dots glow softly, and unlit dots stay faintly visible.
- A faint full-screen dot grid on the same pitch, with a vignette at the edges.
- The date and a status line (battery, charging, next alarm within 24 h) in a thin monospace font.
- One red accent dot, brighter while charging or at 20% battery or below.
- A soft circular reveal when the screen wakes.

It follows your 12- or 24-hour setting. It redraws once a minute, only while it is visible. Each minute's
frame is cached, so the wake animation only copies a bitmap. It needs no permissions: the battery and the
next alarm come from public broadcasts and `AlarmManager.getNextAlarmClock()`. The digits are an original
5x7 design.

To open the preview, then tap **Apply to → Lock screen**:

```powershell
adb shell am start -a android.service.wallpaper.CHANGE_LIVE_WALLPAPER --ecn android.service.wallpaper.extra.LIVE_WALLPAPER_COMPONENT com.minimal.launcher/.DotClockWallpaper
```

On Realme, hide the system's lock-screen clock and notification cards so they don't cover it:

```powershell
adb shell settings put system keyguard_style_clock_enabled 0
adb shell settings put secure lock_screen_show_notifications 0
```

Set either value back to `1` to undo it.

---

## 3. Debloat (Realme)

`debloat/removed-packages.txt` lists the packages, grouped as ads & tracking, Realme stores, duplicate
apps and extras. They are removed with:

```powershell
Get-Content debloat\removed-packages.txt | Where-Object { $_ -and -not $_.StartsWith('#') } |
  ForEach-Object { adb shell pm uninstall -k --user 0 $_ }
```

`--user 0` removes each app from your user account only. The system copy stays, so it is fully reversible:

```powershell
.\debloat\restore.ps1                    # restore everything
.\debloat\restore.ps1 com.heytap.cloud   # restore one app
```

A factory reset also restores every app.

Realme blocks removing or disabling these apps over adb, so they stay unless the phone is rooted:
`com.heytap.market`, `com.nearme.instant.platform`, `com.coloros.assistantscreen`, `com.oplus.themestore`.
`com.nearme.gamecenter` can't be uninstalled, but it can be disabled with `pm disable-user --user 0`.

Review the list before running it on another phone. Don't remove packages you don't recognize.

---

## 4. Security checklist

See [SECURITY-CHECKLIST.md](SECURITY-CHECKLIST.md).
