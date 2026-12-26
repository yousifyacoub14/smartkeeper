# Building SmartKeeper

Version in this tree: **versionCode 16 / versionName 0.9.1**.

## Requirements

- JDK 17 (tested with Temurin 17.0.21)
- Android SDK platform 35 and build-tools 35.0.0
- Gradle 8.9 (or the wrapper)

## Build

```bash
# point the build at your SDK
echo "sdk.dir=/path/to/android-sdk" > local.properties

gradle --no-daemon testDebugUnitTest assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`

## Notes

- The app requests **no permissions at all**; `AndroidManifest.xml` must stay free of
  `INTERNET` and storage permissions. All file access goes through the Storage Access
  Framework on folders the user picks.
- Debug builds are signed with the standard Android debug keystore. Keep the same
  keystore between builds so updates install over the previous version.
- Never commit a keystore or any credentials to this repository.
- Unit tests (`app/src/test`) use Robolectric; `HomeRenderTest` renders the main screens
  to PNG files under `/tmp` for visual checking.
