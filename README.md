# PicTrim

**[Download the APK](https://github.com/sduborg2018-tech/pictrim/releases/latest)**

Makes photos ready for forms and uploads, on any Android phone or tablet (Android 7.0 and newer).
No ads. No internet permission, so photos cannot leave the device. In English and Hindi.

## What version 1.0 does
- **Single compress:** one photo under a KB limit, with the original, a crop or a new size
- **Batch compress:** up to 15 photos, each with its own settings
- **Passport and form photo:** exact pixels and KB range, signature on white paper, name and date
- **Resize:** pixels, percent or print size
- **Crop and rotate:** crop, turn, flip and straighten
- **Photo converter:** JPG, PNG, PDF, WebP, GIF and TIFF. Opens HEIC on Android 9 and newer
- **My presets:** save settings and use them again with one tap
- Receives photos from any app's Share button, saves to Pictures/PicTrim, and shares onwards

## How it is made
The whole interface and all photo work are in `app/src/main/assets/index.html`.
`MainActivity.kt` shows it. `Files.kt` saves, shares and opens HEIC photos.

## Build
Push to GitHub; `.github/workflows/build.yml` builds `app-debug.apk`.
`.github/workflows/test.yml` then runs the app on Android 11 and Android 14:
it compresses a photo, saves it and checks the file.

Publishing a release with a tag such as `v1.0.0` runs `.github/workflows/release.yml`, which adds the APK to the
[download page](https://github.com/sduborg2018-tech/pictrim/releases/latest).

The Play Store file must be signed with your own key. Never put that key in this repository.

[Privacy policy](PRIVACY.md)
