# DeviceLog emulator CI — handoff

What this is: a GitHub Actions workflow that boots an Android emulator, installs the app,
walks every screen, and saves a screenshot + accessibility dump per step so bugs can be
seen without a physical phone.

## Files to add to the repo (magdy111/computer-team-tools)

| file in this handoff | path in the repo |
|---|---|
| `.github/workflows/android-ci.yml` | `.github/workflows/android-ci.yml` |
| `app/src/androidTest/java/com/matbo/imeilog/EmulatorFlowTest.kt` | `app/src/androidTest/java/com/matbo/imeilog/EmulatorFlowTest.kt` |
| `ci-artifacts/.keep` | `ci-artifacts/.keep` |

The repo also needs, in `app/build.gradle.kts`, inside `android { defaultConfig { ... } }`:

```kotlin
testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
```

and at the end of the file:

```kotlin
dependencies {
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
```

## How to run

1. Push the files above on `main` (or run the workflow manually: Actions → android-ci → Run workflow).
2. The job builds `app-debug.apk`, boots an API 30 x86_64 emulator with emulated cameras,
   installs the APK, runs `EmulatorFlowTest`, then pulls everything to `ci-artifacts/`
   and commits it back to the repo. Artifacts are also attached to the run.
3. Tell me the run number when it finishes; I read `ci-artifacts/` from the public repo.

## Notes

- The test is deliberately non-asserting on this first run: it records the screenshot and
  the UI tree at each step so I can write exact assertions from what the WebView really
  exposes to accessibility. Bugs will show up in the screenshots and the dumps.
- The debug variant gets `.debug` package suffix; that is fine for CI and keeps the release
  package untouched.
- Cameras are emulated (`-camera-back emulated`), so the capture path can be walked without
  a real camera. Flash/torch behaviour still needs a real device.
- Do not change anything in `assets/web/`: web files are the web agent's.
