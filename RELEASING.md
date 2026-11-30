# Audilege builds and updates

The Android package ID is `app.yourneeds.foliocue`. Keep this ID and increment `versionCode` in `app/build.gradle` for every release. Version 0.4.50 (build 58) was the last release signed with the original certificate. Version 0.4.51 (build 59) introduces the dedicated Audilege release key.

## Build and sign

1. Use JDK 17 or 21, Android SDK 35 and Gradle 8.14. Run `gradle testDebugUnitTest assembleDebug lintDebug assembleRelease` from the Android project directory.
2. On the Windows signing machine, run the following command with the path to the installed Android Build Tools. The signing utility uses the private signing material in `%LOCALAPPDATA%\YourNeeds\AudilegeSigning` and the established signing lineage. Keep that material outside source control, build artifacts and release uploads.

   ```powershell
   .\tools\sign-release.ps1 -UnsignedApk .\app\build\outputs\apk\release\app-release-unsigned.apk -OutputApk .\Audilege-0.4.51-release.apk -BuildTools "$env:ANDROID_HOME\build-tools\35.0.0"
   ```

3. Use `aapt dump badging` to check the package ID, version name and increasing build number. Run `apksigner verify --verbose --print-certs` on the signed APK and compare its signer to the enrolled Audilege release certificate. The rotation starts at API 28, the minimum Android version Audilege supports. Android verifies that the preceding signer authorized the new key to update the existing installation and retain its data. [Android signing tool](https://developer.android.com/tools/apksigner)

## Test an update

The original signer needs the installed-data and signature-permission capabilities in the lineage. Android 9 checks ownership of the app's AndroidX receiver permission during replacement. Include an Android 9 installation in migration tests.

Install the published preceding APK on a test device, add identifiable profile or library data, and record its state. Install the exact signed candidate over that copy. Confirm the new version is running, the original app data is accessible and the Android installer accepted the update. For the 0.4.50 migration, test the official GitHub APK installation path and check both the new signer and the original certificate in the installed signing history. Keep the candidate private until the in-place update passes.

The updater through 0.4.50 checks the current certificate for exact equality. Its users open the 0.4.51 APK from the official GitHub release once and select **Update** in Android. The platform's own signature and lineage checks still apply. From 0.4.51 the in-app updater accepts the installed signer or an authorized forward rotation. It also checks the application ID, increasing build number, and the size and SHA-256 advertised by GitHub when available.

## Publish

Tag the tested source commit as `v<version>`. Attach `Audilege-<version>-release.apk`, the corresponding source ZIP and their SHA-256 checksums to the GitHub release. Compare the published downloads with the tested files. A public release can be checked and downloaded without a GitHub account. Automatic checks cache a successful result for six hours. **Check for updates** always refreshes it. Older clients also offer a link to Releases in the browser.

Include the exact Audilege commit, native sender, PTP sources, Mbed TLS and its framework submodule, licenses and native build instructions in the source ZIP. The Android project packages sender libraries in `app/src/main/jniLibs`. To rebuild them with NDK 28.2.13676358 and CMake 3.22.1, run `python app/src/main/cpp/build_android.py --sdk <android-sdk> --build-dir <build-directory> --mbedtls <path-to-bundled-mbedtls>` from the source tree.

If Google Play Protect blocks the signed release, use the warning text, package ID, APK digest and public APK URL to request a review. Record the Play Protect result separately from the successful Android update test. [Google Play Protect developer guidance](https://developers.google.com/android/play-protect/warning-dev-guidance)
