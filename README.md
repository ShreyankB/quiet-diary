# Quiet — Encrypted Offline Diary

A calm, privacy-first, `#000000` AMOLED personal journal for Android. Everything stays encrypted on your device — zero cloud, zero analytics, zero ads.

## Security & Privacy
- **Android Keystore AES-256-GCM** encryption for diary entries (`filesDir/vault/entries.enc`) and every attached photo (`filesDir/vault/img_<id>.enc`).
- **Biometric / Device Lock** via native `BiometricPrompt` (auto-wipes decrypted entries & photo cache from RAM on lock).
- **`FLAG_SECURE` enabled** (blocks screenshots, screen recording, and Recents thumbnails).
- **`android:allowBackup="false"`** (never uploaded to cloud auto-backup).
- **Loopback-only `INTERNET`** (`network_security_config.xml` blocks external cleartext traffic and allows only `127.0.0.1` / `localhost` for optional on-device `llama-server`).

## Features
- **Journal Timeline** grouped by month with search and mood filters.
- **Calendar View** with mood-colored day dots, baseline-aligned rounded pills, and quick `Write` action.
- **Distraction-Free Editor** with editable dates, moods, custom tags, encrypted private photo attachments, offline-preferred voice dictation, and custom floating bottom sheets.
- **Portable Encrypted Backups (`.qbackup`)** using `PBKDF2WithHmacSHA256` (120,000 iterations) + `AES-256-GCM`.
- **Local AI Reflection (`Reflect`)** — optional on-device `llama-server` (`127.0.0.1:8080`) suggests mood, tags, a gentle 1-line summary, a reflection prompt, and weekly mood insights.

## Build (No Gradle / Android Studio Required)
Requires **JDK 17+**, **Android SDK Build-Tools 35.0.0**, and **Platform android-35** (`ANDROID_HOME`). Generate your own local keystore before signing.

```bash
BT="$ANDROID_HOME/build-tools/35.0.0"
PLATFORM="$ANDROID_HOME/platforms/android-35/android.jar"
mkdir -p build/gen build/obj build/dex
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -I "$PLATFORM" --manifest AndroidManifest.xml --java build/gen -o build/unaligned.apk build/res.zip
javac -source 11 -target 11 -cp "$PLATFORM" -d build/obj $(find src build/gen -name '*.java')
"$BT/d8" --lib "$PLATFORM" --output build/dex $(find build/obj -name '*.class')
(cd build/dex && zip -q ../unaligned.apk classes.dex)
"$BT/zipalign" -f -p 4 build/unaligned.apk build/aligned.apk
"$BT/apksigner" sign --ks debug.keystore --ks-pass pass:android --out quiet-diary.apk build/aligned.apk
```
