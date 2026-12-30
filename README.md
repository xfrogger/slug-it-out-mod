# Slug It Out! Mod

Unofficial mod for **Slugterra: Slug It Out!** with dual screen, buttons and offline achievements.

This repository contains the mod only, **not the game**. You patch your own copy.

| Download (see Releases) | Device | Status |
| --- | --- | --- |
| `Slug-It-Out-Mod-Installer.apk` | Both: applies the mod on the device, no computer needed | Tested on AYN Thor |
| `Slug-It-Out-Mod-AYN-Thor-Android-13.zip` | AYN Thor, Android 13 | Tested |
| `Slug-It-Out-Mod-Phone-Android-15-17.zip` | Phones, Android 15 to 17 | Experimental, not tested on a phone yet |

Both zips contain the same patcher for computers: the mod detects the device when it starts.

# AYN Thor

## Features

- **Real dual screen:** the battle grid and your slugs are drawn on the bottom screen, the fight stays on top. In menus the bottom screen shows Slugterra artwork.
- **Full button support** in menus and battles.
- **Mod menu** (SELECT, or the gear icon on the bottom screen): A button mode, 7 backgrounds, animated backgrounds, language, achievements.
- **24 offline achievements**, without Google Play.
- **Mod menu languages:** English (default), Italian, Spanish, French, German.

## Controls

| Button | Menus | Battle |
| --- | --- | --- |
| D-pad / left stick | Move the selection | Move the cursor |
| A | Confirm | Pick a piece, then press a direction to move it |
| B | Back | Cancel the pick |
| X, Y, L1, R1, L2, R2 | - | Fire the slugs, from top to bottom |
| START | - | Pause |
| SELECT | Mod menu | - |

In battle the grid and slugs respond to touch on the bottom screen only. On the top screen only the pause button works.

## Status

Tested on an AYN Thor with Android 13: menus, chapter selection, moving pieces with buttons and touch, pause, mod menu, and the on-device installer.
Not tested yet: firing slugs with the buttons, unlocking an achievement.

## Known issues

- The game closes when you leave it, like the original. Finished levels are kept.
- The "+" next to the coins shows a shop error: the original store no longer exists. Choose "No".

# Phones

## Features

- **Made to install on Android 15 and newer:** raises the target SDK to the minimum those versions accept and fixes the old native libraries.
- **Mod menu** (gear icon, top left): language, achievements and the other mod settings.
- **24 offline achievements**, without Google Play.
- **Mod menu languages:** English (default), Italian, Spanish, French, German.

The game is played by touch, on one screen, as in the original.

## Status: experimental

**Not tested on a real Android 15, 16 or 17 phone yet.** The same build runs on Android 13. Reports are welcome in Issues.

## Known issues

- **The game is 32-bit. It cannot run on phones that only support 64-bit apps**, such as recent Pixels and, as reported by a user, the Galaxy S25+. The installer app checks this when you open it.
- The game closes when you leave it, like the original. Finished levels are kept.
- when u get damaged sometimes the bottom screen bugs for a second

## What you need

Your own copy of **Slugterra: Slug It Out! 2.9.3** as an APK with the game data inside (about 373 MB). The game is not included. SHA-256:
`399203245dec22831c74ae558785a04415c62c0ccd93891063164edbe88f4b0b`

There are two ways to apply the mod. The result is the same.

## Method 1: on your device, no computer needed (recommended)

1. Copy the game APK to your device.
2. Download `Slug-It-Out-Mod-Installer.apk` below, install it and open it. Android may warn you because it does not come from the Play Store.
3. Choose **Normal coins** or **Infinite coins** (always 5,242,880).
4. Tap **Choose the game APK**. The first time, allow the app to install apps, go back and tap the button again.
5. Pick the game APK, keep the screen open while it works, then confirm the installation.

You need 1.7 GB of free space. The installer checks that the file is the supported version, and tells you if your device cannot run the game.

Keep the installer on your device: it holds the key needed to update the modded game later.

## Method 2: on a computer

Requirements: Python 3.8+, Java 11+ and Android SDK build-tools (tested with 32.0.0), with `ANDROID_HOME` set. Alternatively set `BUILD_TOOLS` to the build-tools folder.

Download and unpack the zip, then run one of these:

```
python patch.py your-game.apk normal
python patch.py your-game.apk infinite-coins
```

The result is `Slug-It-Out-normal.apk` or `Slug-It-Out-infinite-coins.apk`. Copy it to your device and open it, or run `adb install <file>`. The first run creates `my-signing-key.keystore`: keep it, because updates must be signed with the same key.

## Good to know

- Both versions show up as "Slug it Out!", can be installed next to the original game and start with a fresh save.
- The two methods use different signing keys. To switch from one to the other you must uninstall the modded game first, which deletes its save.

## Building from source

`bin/` already contains the compiled mod. To rebuild it, set `ANDROID_HOME`, `NDK` and `JAVA_HOME`, then run `source/build.sh`.

`app/` is the on-device installer. To rebuild it, set `ANDROID_HOME`, `JAVA_HOME`, `KEYSTORE` and `KEYPASS`, then run `app/build.sh out.apk`. It uses apksig from the Android Open Source Project (Apache License 2.0).

## Legal

Unofficial fan project, not affiliated with or endorsed by the owners of Slugterra. No game files are included: you need your own copy of the game. All game names, artwork and code belong to their owners.
