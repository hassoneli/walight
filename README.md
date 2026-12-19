# WaLight

Standalone Wear OS WhatsApp client (QR-code linked, 1:1 WhatsApp voice calling, voice messages, photo viewing & sending, archive folder).

## Download

Get the latest signed APKs from the **[Releases page](https://github.com/hassoneli/walight/releases/latest)**:

- **`walight-1.0.7-universal.apk`** — **Recommended** (works on every Wear OS watch; no need to check your watch's CPU architecture)
- **`walight-1.0.7-armeabi-v7a.apk`** — Smaller APK for 32-bit Wear OS userspace watches (e.g., Samsung Galaxy Watch 4 / 5 / 6 / 7 / Ultra, Pixel Watch 1 / 2)
- **`walight-1.0.7-arm64-v8a.apk`** — Smaller APK for 64-bit Wear OS userspace watches (e.g., Pixel Watch 3, OnePlus Watch 2 / 3)
- **`walight-1.0.7-x86_64.apk`** — For Wear OS emulators

*(Tip: Use [WearOS Installer](https://github.com/hassoneli/wearos_installer/releases/latest) — once connected, it displays your watch's exact CPU ABI automatically.)*

## How to Install on Your Wear OS Watch (Phone Only, No PC Needed)

Wear OS does not allow tapping `.apk` files directly on the watch, so the easiest way is sending the APK from your Android phone over Wi-Fi using **Wear Installer 2** (free on Google Play).

### 1. Download the APK on your Android phone
Open the **[Latest Release](https://github.com/hassoneli/walight/releases/latest)** in your phone's browser and download **`walight-1.0.5-universal.apk`**.

### 2. Enable Wireless Debugging on your watch
1. Connect your **phone and watch to the same Wi-Fi network**.
2. On your watch, open **Settings → About watch → Software information** (or **System → About → Versions** on Pixel Watch) and tap **Build number** (or **Software version**) **7 times** until it says *"Developer mode turned on"*.
3. Go back to **Settings → Developer options**.
4. Turn on **ADB debugging** and **Wireless debugging** (on older Wear OS: **Debug over Wi-Fi**).
5. Tap **Wireless debugging** — note the **IP address & port** shown (e.g. `192.168.1.42:37845`). Keep this screen open.

### 3. Install from your phone with Wear Installer 2
1. Install **Wear Installer 2** from Google Play on your Android phone and open it.
2. Tap the **Custom APK** tab and select **`walight-1.0.5-universal.apk`** from your phone's Downloads folder.
3. Follow the on-screen prompt to enter your watch's **Wireless debugging** IP/port (and the 6-digit pairing code if prompted on Wear OS 4/5 via **Pair new device** on the watch).
4. Tap **Install** and approve the debugging prompt on your watch if shown.
5. Once finished, turn **Wireless debugging** / **ADB debugging** back **off** on your watch to save battery.

## Alternative: Install from a PC via ADB

If you have `adb` installed on a computer on the same Wi-Fi network:

```bash
# Pair once (Wear OS 4+): use IP:PAIR_PORT and 6-digit code from Wireless debugging -> Pair new device
adb pair <WATCH_IP>:<PAIR_PORT>

# Connect using the main Wireless debugging IP:PORT
adb connect <WATCH_IP>:<PORT>

# Install the APK
adb install -r walight-1.0.5-universal.apk
```
