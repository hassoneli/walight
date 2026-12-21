# WaLight

Standalone Wear OS WhatsApp client with **zero battery drain** (QR-code linked, 1:1 WhatsApp voice calling, voice messages, photo viewing & sending, archive folder).

## Download

Get the latest signed APKs from the **[Releases page](https://github.com/hassoneli/walight/releases/latest)**:

- **`walight-1.0.8-universal.apk`** — **Recommended** (works on every Wear OS watch; no need to check your watch's CPU architecture)
- **`walight-1.0.8-armeabi-v7a.apk`** — Smaller APK for 32-bit Wear OS userspace watches (e.g., Samsung Galaxy Watch 4 / 5 / 6 / 7 / Ultra, Pixel Watch 1 / 2)
- **`walight-1.0.8-arm64-v8a.apk`** — Smaller APK for 64-bit Wear OS userspace watches (e.g., Pixel Watch 3, OnePlus Watch 2 / 3)
- **`walight-1.0.8-x86_64.apk`** — For Wear OS emulators

*(Tip: Use **[WearOS Installer](https://github.com/hassoneli/wearos_installer)** — once connected, it displays your watch's exact CPU ABI automatically.)*

## How to Install on Your Wear OS Watch (Phone Only, No PC Needed)

Wear OS does not allow tapping `.apk` files directly on the watch, so the easiest way is sending the APK from your Android phone over Wi-Fi using **[WearOS Installer](https://github.com/hassoneli/wearos_installer)** — a free, open-source, ad-free Android companion app built for modern Wear OS 4 / 5+ watches with automatic random-port Wireless Debugging discovery, TLS pairing, and sticky APK selection.

### 1. Install WearOS Installer on your Android phone
Download and install the latest APK from the **[WearOS Installer Releases page](https://github.com/hassoneli/wearos_installer/releases/latest)** on your Android phone (Android 8.0+).

### 2. Get the WaLight APK
Open the **[WaLight Latest Release](https://github.com/hassoneli/walight/releases/latest)** on your phone and either:
- Download **`walight-1.0.8-universal.apk`** to your phone, **or**
- Copy the direct `.apk` link to paste into WearOS Installer's **From URL** option.

### 3. Enable Wireless Debugging on your watch
1. Connect your **phone and watch to the same Wi-Fi network**.
2. On your watch, open **Settings → About watch → Software information** *(Pixel Watch: **System → About → Versions**)* and tap **Build number** *(or **Software version**)* **7 times** until it says *"Developer mode turned on"*.
3. Go back to **Settings → Developer options**.
4. Turn on **ADB debugging** and **Wireless debugging** *(on older Wear OS: **Debug over Wi-Fi**)*.

### 4. Pair & Install with WearOS Installer
1. Open **WearOS Installer** on your phone and tap **Pick APK** to select **`walight-1.0.8-universal.apk`** *(or tap **From URL** and paste the release APK link)*. Your APK stays selected across retries and restarts.
2. **First time only (Pair):** On your watch, tap **Wireless debugging → Pair new device**. WearOS Installer automatically discovers your watch's random pairing port — just type the **6-digit code** and tap **Pair**.
3. After pairing, WearOS Installer automatically discovers your watch's live connect port and connects *(manual `IP:Port` fallback is also available if your router blocks mDNS)*.
4. Tap **Install on Watch** *(and **Launch on Watch** once complete)*.
5. Once finished, turn **Wireless debugging** / **ADB debugging** back **off** on your watch to save battery.

## Alternative: Install from a PC via ADB

If you have `adb` installed on a computer on the same Wi-Fi network:

```bash
# Pair once (Wear OS 4+): use IP:PAIR_PORT and 6-digit code from Wireless debugging -> Pair new device
adb pair <WATCH_IP>:<PAIR_PORT>

# Connect using the main Wireless debugging IP:PORT
adb connect <WATCH_IP>:<PORT>

# Install the APK
adb install -r walight-1.0.8-universal.apk
```
