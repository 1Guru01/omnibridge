# OmniBridge for Android

This Kotlin and Jetpack Compose companion shows live battery and charging state. The Windows PC row starts [pairing and status sharing](../../PAIRING.md). The app uses CameraX and ZXing for QR scanning, Android NSD to discover the already paired PC on Wi-Fi, OkHttp for encrypted status sync and Android Keystore to protect the saved pairing. A one-file send flow through Android’s document picker is in development; each transfer requires Windows approval. Discovery supplies candidate addresses only; the certificate from the QR remains the trust anchor.

## Open in Android Studio

Open `C:\OmniBridge\apps\android` as a project, use Android Studio’s bundled JDK and allow Gradle to sync. Select the Android 17 virtual phone in Device Manager, start it and click Run. On a low-memory PC, build first and start the virtual phone afterward.

The project uses SDK 37.0, Build Tools 36.0.0, Android Gradle Plugin 9.2.1 and the included Gradle 9.4.1 wrapper. Minimum SDK is 26. The first build downloads Gradle and the app dependencies.

## Build from Windows PowerShell

These settings apply to the current terminal. Change the SDK or Android Studio paths if you installed them elsewhere.

```powershell
Set-Location C:\OmniBridge\apps\android
$env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$env:ANDROID_AVD_HOME = "$HOME\.android\avd"
$env:Path = "$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:Path"
.\gradlew.bat --no-daemon --max-workers=2 "-Pkotlin.compiler.execution.strategy=in-process" :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

The APK is written to `app\build\outputs\apk\debug\app-debug.apk`. The development signing key is local to your build environment. Never commit keys or device pairing codes.

For the test emulator running on port 5562, you can also install and open the APK from the same PowerShell window. If you started a different emulator from Android Studio, use its Run button instead.

```powershell
adb.exe -s emulator-5562 install -r .\app\build\outputs\apk\debug\app-debug.apk
adb.exe -s emulator-5562 shell am start -W -n app.omnibridge.android/.MainActivity
```

## Verify the app

1. Tap **Name this phone**. An empty name should keep **Save name** disabled. Save a short name. Check that the device row updates.
2. Open the settings gear. Select a theme. Close and reopen the app to verify both choices persist.
3. Tap the phone row to edit its name. Cancel an edit to leave the saved name unchanged.
4. Tap the Windows PC row to pair. Check that a battery change appears on the PC. Pause and resume using **Manage connection**. Open **Local only** to review what the app shares.

On a physical Android 11+ phone, use [Android Studio wireless debugging](https://developer.android.com/studio/run/device) on a trusted Wi-Fi network or connect over USB. Select the phone as the run target in Android Studio. Wireless debugging installs the app. OmniBridge then uses its own QR code to pair.
