# Pair a phone with OmniBridge

OmniBridge shares display names, Android battery percentage and charging state with one approved Windows PC. Both apps must be running. Android can continue sharing in the background through a foreground service. You can pause it in the app or from its notification.

## Start on a private Wi-Fi network

1. Open [OmniBridge for Windows](apps/desktop/README.md). Install [OmniBridge for Android](apps/android/README.md) using Android Studio. The Nothing phone can use Android Studio wireless debugging without a USB cable.
2. Connect both devices to the same trusted Wi-Fi subnet. On Windows, use `ipconfig` to find the Wi-Fi adapter’s IPv4 address. Select **Pair phone** or the Android row, choose that private address and click **Show QR code**.
3. On Android select **Pair with PC** or the Windows row. Choose **Scan QR code**. Allow camera access and, on Android 17, nearby device access for the local connection. Notification access lets you pause sharing from the notification.
4. Scan the code on your own PC. The invitation expires after two minutes and can be claimed once. Compare the six digits on both screens. If they match, select **Codes match · Approve** on Windows. Otherwise cancel and start again.
5. The Windows Android row should show **Connected**, the phone name and its latest battery reading. Android should show the PC’s display name. A name change is included in the next status exchange.

## Using the emulator instead

Choose **Android emulator · This PC only** in the Windows address list. Windows listens on loopback and the stock emulator reaches it through its special host alias. Use a running emulator with Wi-Fi enabled. Capture only the QR square with its white margin, drag the local image into the emulator, then choose **Open local QR image** on Android and select the image from Downloads. Keep the image private, avoid cloud clipboard or screenshot sync and remove both copies after scanning. Always compare the digits before approving.

The following PowerShell commands change readings on the temporary emulator used for development. Replace the serial with the one shown by `adb.exe devices` for your emulator. Restore the reading with the last command.

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb devices
& $adb -s emulator-5562 shell dumpsys battery set level 63
& $adb -s emulator-5562 shell dumpsys battery set status 3
& $adb -s emulator-5562 shell dumpsys battery set status 2
& $adb -s emulator-5562 shell dumpsys battery reset
```

The two states should read **On battery** and **Charging** on both screens.

## Reconnect, pause and revoke

- Close Windows, then reopen the app. Android should show **Offline** while waiting. It retries automatically with increasing delays of up to about 30 seconds. Losing Wi-Fi and rejoining the same network also prompts a reconnect.
- Select **Manage connection → Pause sharing** on Android to stop the service. Select **Resume sharing** to reconnect. If Android stops the service, opening OmniBridge resumes an unpaused pairing.
- On Windows choose **Manage connection → Revoke pairing → Confirm revocation**. This removes the PC’s protected pairing and closes the listener. A connected phone receives a denial if the network is still reachable. On Android use **Forget PC** to clear its local credential, even when the PC is offline.
- If the PC changes addresses or identity, revoke on Windows and forget on Android, then generate a fresh QR code. The app does not discover new addresses yet.
- If pairing is interrupted, cancel and generate a fresh code. If one device shows an existing pairing, clear it on that device first. Check the selected adapter, local network permission, Wi-Fi client isolation and whether Windows permits this app on the trusted private network. OmniBridge makes no firewall changes. TCP 8765 is for local use only.
