# PicTrim

Compress and resize photos on any Android phone or tablet (Android 7.0 and newer).
No ads, no limits, no internet permission.

## What version 0.1 does
- Pick one photo or many, or send photos to PicTrim from any app's Share button
- Longest side presets: Original, 4K, 1920, 1280, 1080, 720 px
- JPG, WebP or PNG output
- Quality slider, or "Fit under a file size" (for example under 200 KB)
- Live preview with before and after size
- Save into a folder you choose, or share straight to another app
- Removes hidden photo details (EXIF, including GPS location) from every copy
- Shows how much space PicTrim has saved you

## Build
Push to GitHub; the workflow in `.github/workflows/build.yml` builds `app-debug.apk`.
Download it with `gh run download -n app-debug`.

Before publishing on Google Play, change `applicationId` in `app/build.gradle.kts`
to an ID of your own.
