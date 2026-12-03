# Latest First

[![Build](../../actions/workflows/build.yml/badge.svg)](../../actions/workflows/build.yml)

An Android app that fixes phone notifications. It puts the newest notification first, groups chats by conversation, and redraws each app's notifications as a tidy stack of cards that open in place.

Android sorts the notification shade (the list you pull down from the top of the screen) by importance, not by time, so a new message can sit under older ones. Chat apps also post the same message again, which makes the phone buzz again. Latest First keeps the newest message on top and buzzes only for messages that are really new.

It works only on the phone. It has no internet permission, so it cannot send your notifications anywhere.

> No screenshot yet. To see it on your own phone without showing real messages, use "Try it" below.

## What it does
- Sorts notifications so the latest one is always on top.
- Groups chat messages by conversation and shows a "Show N older notifications" button.
- Draws stacks of cards that open and close in place in the notification shade.
- Uses small helper apps ("proxies"). Android groups notifications by the app that posts them, so Latest First posts each source app's cards through a helper that carries that app's name and logo. That is how each app gets its own stack. The list is in `LatestFirst/proxy/apps.txt`.
- Hides spam, on by default: promos, subscription pushes and scam texts. A hidden notification is removed from the shade and kept for 7 days under "See hidden spam" in the app, where "Not spam" brings it back. Codes, payments, deliveries and bookings are never hidden, and neither are group chats or chats you have replied in. A message from an unsaved number that uses scam words (a prize, work from home) can be hidden by mistake, so look at "See hidden spam" now and then. To keep every notification, turn off "Hide spam" in the app.
- Runs a separate spam and fact-check trial that only records what stricter rules would hide. The trial hides nothing.
- Leaves calls, alarms, music, maps, downloads and one-time codes with the phone, as normal notifications.

## Try it
Open Latest First and tap "Send sample notifications". It posts made-up chats (one is a group chat) and three news items, all marked "(demo)". Pull down the shade to see them. 15 seconds later one more message arrives as a banner, so you can try tapping it from the home screen. "Remove samples" takes them away again and cancels the banner if it has not arrived yet. Your real notifications are not touched.

## What it needs
- An Android 12 or newer phone (minSdk 31). It has only been tested on one OnePlus phone (OxygenOS), so other phones may behave differently.
- To build: JDK 17 or newer and the Android SDK (platform 35, build-tools 35.0.1). The Gradle wrapper (`LatestFirst/gradlew`) downloads the right Gradle version (8.11.1) the first time it runs.
- To install over USB: adb (Android Debug Bridge, part of the Android SDK platform-tools), with USB debugging turned on in the phone's developer options.
- The helper scripts in `kit/` and `LatestFirst/usbfix.sh` are Windows-only: PowerShell plus Git Bash, calling `adb.exe`. They expect one tools folder (`TOOLS`) holding `jdk21`, `sdk`, `gradle`, `gradle-home` and `pt35/platform-tools`. On Linux or macOS, build with the Gradle wrapper and use your own adb, as shown below.

## Install and use
There is no ready-made APK yet: no release has been published. Until one is, build the app yourself as below. When a release exists, its page on GitHub carries `LatestFirst-<version>.apk`, signed with this project's own release key; install it with `adb install` or by opening it on the phone.

1. Build the app. Tell Gradle where the Android SDK is, either with the `ANDROID_HOME` environment variable or with a line `sdk.dir=<path to the SDK>` in `LatestFirst/local.properties`. Then:
   ```
   cd LatestFirst
   ./gradlew :app:assembleDebug
   ```
   On Windows, use `gradlew.bat` instead of `./gradlew`. The APK is `LatestFirst/app/build/outputs/apk/debug/app-debug.apk`. Plain `./gradlew assembleDebug` also builds every helper app, which is slow.
2. Install it from the `LatestFirst` folder:
   ```
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
   `-r` updates an existing install and keeps its settings. If adb says `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, the old copy was signed with a different key (for example a release APK and your own build): remove it with `adb uninstall app.latestfirst` (this deletes its settings), then install again.
3. Open Latest First and follow its setup list. Notification access and permission to post notifications are required. The app also asks you to stop battery saving from closing it. Usage access and the shade helper are recommended but not required (see "Permissions and privacy"). On Android 13 and newer, a switch may be greyed out with "Restricted setting": open App info, tap the menu at the top right, choose "Allow restricted settings", and try again.
4. Optional: `adb shell pm grant app.latestfirst android.permission.WRITE_SECURE_SETTINGS` lets Latest First switch the shade helper on only when a tap needs it, which saves battery. Without it, leave the helper on.
5. Optional: add helper apps (see below), so each app gets its own stack with its own name and logo. Without helpers, Latest First posts the cards under its own name.

## Permissions and privacy
Latest First has no internet permission, so nothing it reads can leave the phone. The helper apps have none either. Neither has any third-party library.

| Permission | Why it is needed |
|---|---|
| Notification access (required) | To read notifications and post them again in the right order. |
| Post notifications (required) | To show the re-sorted cards. |
| Ignore battery optimizations (recommended) | So the phone's battery saver does not close it. If it is closed, notifications go back to normal until you open it again. |
| Usage access (recommended) | To notice that you opened an app yourself, so the copies of its notifications go away. |
| Accessibility service, the "shade helper" (recommended) | To open a stack in place when you tap it. It only watches the notification shade (Android's `com.android.systemui`). With `WRITE_SECURE_SETTINGS` granted, it is on only for a few seconds after a tap. |
| Write secure settings (optional, adb only) | To switch the shade helper on and off for each tap. |
| Query all packages | To find its helper apps and show app names. |
| Vibrate | To buzz once for a new message. |

What it keeps is stored in the app's private folder on the phone: the current cards, the hidden spam (7 days), the trial list (14 days), and a small log (`files/lf.log`, two files of 256 KB at most) that can hold notification titles. Android backup is turned off for the app, so none of this goes to a cloud backup. Uninstalling the app deletes all of it.

## Helper apps
Each app that gets its own stack needs one helper app. The helper for an app is named by its suffix: the app's package name with dots turned into underscores, for example `com_whatsapp` for `com.whatsapp`.

To build and install one helper on any computer (WhatsApp here):
```
cd LatestFirst
./gradlew :proxy:assembleCom_whatsappDebug
adb install -r proxy/build/outputs/apk/com_whatsapp/debug/proxy-com_whatsapp-debug.apk
adb shell pm grant app.latestfirst.p.com_whatsapp android.permission.POST_NOTIFICATIONS
adb shell am start -n app.latestfirst.p.com_whatsapp/app.latestfirst.proxy.Setup
```
The Gradle task is `assemble`, then the suffix with its first letter in capitals, then `Debug`. The `pm grant` line is for Android 13 and newer. The last line runs the helper once, which links it to Latest First. A helper has no icon in the app drawer, so this command is the only way to start it. Without it, Latest First ignores the helper.

On Windows, the kit does this for many helpers at once. First put the suffixes you want in `kit/rollout.txt`, one per line, each main helper before its `_x2`, `_x3` extras. The file as shipped is a short example (WhatsApp, a second WhatsApp stack, Telegram and Gmail), so replace it with your own list. Then copy `kit/local.env.example` to `kit/local.env` and fill it in, run `kit/build_fam.ps1` (builds every helper listed in `kit/rollout.txt` into `apk/fam/`) and `kit/install_fam.sh` (installs them, grants the permission and runs each helper once; helpers already on the phone are not installed again). The bash scripts read `kit/local.env` last, so a value set there wins over the same environment variable; `build_fam.ps1` uses `TOOLS` and `AAPT2` from the environment when they are set. `build_fam.ps1` runs Gradle with `--offline`, so run one normal Gradle build first to download its dependencies. If aapt2 (the Android resource compiler) fails on a long Windows path, set `AAPT2` in `kit/local.env`; the script passes it to Gradle as `-Pandroid.aapt2FromMavenOverride`.

## Add your own apps
1. Find the app's package name, for example with `adb shell pm list packages`.
2. Add a line to `LatestFirst/proxy/apps.txt` in the form `suffix|label|package|icon kind`, for example `com_example_app|Example|com.example.app|adaptive`.
3. Put the app's icon in `LatestFirst/proxy/flavors/<suffix>/res/`. The build needs it, because a helper has no default icon. Copy the layout of an existing folder: `adaptive` uses `drawable-nodpi/ic_bg.png` and `ic_fg.png` with `mipmap-anydpi/ic_launcher.xml`; `legacy` uses `mipmap-xxxhdpi/ic_launcher.png`.
4. Build and install it as shown under "Helper apps". With the Windows kit, add the suffix to `kit/rollout.txt` first.

For a busy app, add more helpers with `_x2`, `_x3` and so on at the end of the suffix. They share the first one's icon folder. An extra helper works only when the app's main helper is installed too.

Do not make helpers for banking or payment apps. A helper shows another app's name and logo, and that should never be possible for an app that moves money.

## Project layout
- `LatestFirst/app/`: the Latest First app. Unit tests for the spam rules are in `app/src/test/` (`./gradlew :app:testDebugUnitTest`).
- `LatestFirst/proxy/`: the helper apps, one per line of `apps.txt`.
- `LatestFirst/fakesrc/`: test apps that post sample notifications, under their own package names, when sent adb commands.
- `kit/`: Windows scripts that build and install many helpers at once, and test helpers.
- `tools/`: the maintainer's publishing tool and the tests for it and for the kit scripts (`python -m unittest discover -s tools`).

## Files not in the repository
These are kept out on purpose and can be recreated:
- Built APKs and `build/` folders: run the Gradle build again.
- `.gradle/`, the JDK and the Android SDK: download them again from their official sites.
- Personal notes, screenshots and test captures with real notifications: not published.
- `kit/local.env` (tool paths and phone serial): copy from `kit/local.env.example`.

## License
MIT for the code. See `LICENSE`. The app icons in `LatestFirst/proxy/flavors/` are trademarks of their owners and are not covered by the MIT licence; see `NOTICE`.
