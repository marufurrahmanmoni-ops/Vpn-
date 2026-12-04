# Building CloudMerge

## Requirements

- JDK 17 or newer (the build targets Java 17; CI uses 21)
- Android SDK with **platform `android-37.2`** (Compose 1.13 needs compileSdk 37.1+) and build-tools 37
- Internet access to Google Maven and Maven Central on the first build
- For *Other clouds*: Go (1.22+; it downloads the Go 1.26 toolchain rclone asks for) and the Android NDK (`ndk;30.0.16248370`). Without them the app still builds, and *Other clouds* says rclone is not included

Android Studio (Narwhal or newer) can open the `cloudmerge/` folder directly. From the command line:

```bash
cd cloudmerge
echo "sdk.dir=$ANDROID_HOME" > local.properties     # only if ANDROID_HOME isn't set
tools/build-rclone.sh build/rclone all   # optional, ~4 min: rclone for arm64 + armv7, and a host copy for tests
./gradlew :app:testDebugUnitTest    # 106 tests: unit, Robolectric, MockWebServer, end-to-end, real rclone
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease      # app/build/outputs/apk/release/app-release.apk (R8-minified)
./gradlew :app:lintDebug            # 0 errors expected
```

Versions are pinned in `gradle/libs.versions.toml`: AGP 9.5, Kotlin 2.4, Gradle 9.7 wrapper.

The debug APK is about 85 MB because it is neither shrunk nor minified (it includes the full Material icon set). The release APK is about 6 MB without rclone and about 63 MB with it.

### rclone

`tools/build-rclone.sh` downloads the official rclone v1.76.0 source release from `downloads.rclone.org`, checks its SHA-256, and builds it with the NDK's clang (`CGO_ENABLED=1 GOOS=android`, API 29). cgo is required: a pure-Go Linux build can't resolve DNS on Android. The result goes to `build/rclone/jniLibs/<abi>/librclone.so`; Gradle picks that folder up automatically and packages it uncompressed-extracted (`useLegacyPackaging`), because Android only lets an app execute files from its native-library folder. The name ends in `.so` only for that reason; it is the unmodified rclone program (MIT licence). The arm64 build uses 16 KB-aligned segments. The host copy (`build/rclone/host/rclone`) is used by `RcloneClientTest`; the test is skipped if it is missing. CI builds and caches it.

Robolectric's Android runtime jar is resolved through Gradle (`prepareRobolectricJars`), and tests run in Robolectric's offline mode. This makes test runs reproducible in CI and behind proxies.

## Signing

| Build | Key | Notes |
|---|---|---|
| debug | `keystore/dev-debug.keystore` (alias `cloudmergedev`, password `android`) | Committed **on purpose**, so every checkout and the prebuilt APK share one SHA-1 that can be registered with Google once. It is a development key and protects nothing secret. |
| release | Your own key from Gradle properties, otherwise the same dev key | See below |

The prebuilt `apk/CloudMerge-1.1.0.apk` is the **release** build (minified), signed with the dev key. Its SHA-1 is `56:C7:34:5C:82:2A:9D:7C:48:EB:B9:FE:80:63:C7:C1:B4:DB:61:AA`.

### Release signing with your own key

```bash
keytool -genkeypair -v -keystore ~/cloudmerge-release.jks -alias cloudmerge \
        -keyalg RSA -keysize 4096 -validity 10000
```

Add this to `~/.gradle/gradle.properties` (never commit it):

```properties
CM_KEYSTORE=/home/you/cloudmerge-release.jks
CM_KEYSTORE_PASSWORD=...
CM_KEY_ALIAS=cloudmerge
CM_KEY_PASSWORD=...
```

Then run `./gradlew :app:assembleRelease` (or `:app:bundleRelease` for Google Play). Register the new key's SHA-1 as a second Android OAuth client ([GOOGLE_CLOUD_SETUP.md](GOOGLE_CLOUD_SETUP.md)). If you use Play App Signing, register Play's app-signing SHA-1 as well.

Keep the release keystore and its passwords backed up. Losing them means you can never ship an update to installed copies.

## Continuous integration

`.github/workflows/cloudmerge-build.yml` (at the repository root) runs when files under `cloudmerge/` change, and can also be started manually. It runs the unit tests, lint, and the debug and release builds, then uploads both APKs and the test reports as artifacts.

## Verifying an APK

```bash
sha256sum -c apk/SHA256SUMS.txt
$ANDROID_HOME/build-tools/37.0.0/apksigner verify --print-certs apk/CloudMerge-1.1.0.apk
```
