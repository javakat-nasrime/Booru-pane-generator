# App Sweep

Android app that lists installed apps with size, last-used time, category and install source, so unused games can be found and uninstalled in bulk.

## Features

- Lists installed apps with icon, name, total size (app + data + cache), last time on screen, total screen time, declared category, installer and install date.
- Filters: category (all / games / games + uncategorized / uncategorized), unused for 30/90/180/365+ days, hide system apps, search.
- Sorting: size, last used, name, install date.
- Multi-select, then uninstall: Android shows its own confirmation for each app, one after another.
- Export the selection as an `adb shell pm uninstall` script, to remove many apps from a PC without per-app prompts.
- Paid-app detection from a Google Takeout export: rows show "Paid $X" and the number of in-app purchases, with a filter for paid / in-app / nothing spent.

The default view is games and uncategorized apps not used for 90+ days (and installed more than 90 days ago), sorted by size.

## Limits

- **Category** comes from the app's manifest (`android:appCategory` / legacy `isGame`). Many apps declare none; those show as "Uncategorized", which is why the default filter includes them.
- **Last used** comes from `UsageStatsManager` yearly buckets, about 2 years. Usage before a factory reset or phone migration is not available. The summary line shows how far back the data goes.
- **Paid apps** come from an imported Takeout export, matched by package name when the export has one, otherwise by title. A Play title matches when it equals the app's label, ignoring a subtitle after ":" or " - ". In-app items match through the app name Play puts in parentheses ("500 Gems (Clash Royale)"). Apps whose Play name differs from the on-device label are missed.
- Uninstalling deletes app data, including local game saves.

## Install

Sideload `app-release.apk` (signed with a debug key; see Build). On first launch, grant **Usage access** when prompted: sizes and last-used times need it.

## Importing purchases

1. Go to takeout.google.com, click "Deselect all", tick only **Google Play Store**, and export as a **.zip**.
2. Download the zip to the phone.
3. In App Sweep: ⋮ → **Import Google Takeout…** → pick the zip. Picking `Purchase History.json` from the export works too.

Imported records are stored in the app's private storage and matched again on every scan. ⋮ → **Clear purchase data** removes them.

Only purchase and order history files are read; library and install history are ignored because they also list free apps. Free promotions ($0.00) and non-app purchases (books, movies) are skipped.

## Build

Requires JDK 17+ and the Android SDK (platform 35).

```
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew testDebugUnitTest assembleRelease
# app/build/outputs/apk/release/app-release.apk
```

The release build is signed with the local debug key so it installs without extra setup. APKs built on different machines have different debug keys, so updating across them requires uninstalling first.
