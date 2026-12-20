# Dosh PDF — Scribd Saver

**Download Scribd & Studocu documents as PDF — on Android and Windows.**

## 📱 Android — `ScribdSaver-v1.apk`

1. Download the APK → tap it → allow "Install from unknown apps" → Install
2. Open **Scribd Saver** → paste a link or **Share** from Chrome
3. PDFs land in **Downloads → Scribd Saver**

**Features:** Scribd + Studocu (auto-detected) · Dark/light mode · Library with history · Google Drive backup · AI chat (paste your own Gemini API key in Settings → AI — free at aistudio.google.com)

**Source:** [`android/`](android/) — Kotlin, Gradle. Build with Android Studio or `gradle assembleDebug`.

## 🖥️ Windows — `desktop/`

Double-click **`ScribdSaver.exe`** (in Releases, or build from source).

**Source:** [`desktop/`](desktop/) — Python + tkinter. `RUN-WINDOWS.bat` to run, `INSTALL-WINDOWS.bat` for one-time setup. GitHub Actions workflow included (`.github/workflows/build-windows.yml`) builds the `.exe` automatically on every push.

## Notes

- If Cloudflare shows a "verify you are human" check, tap it once — downloads continue automatically.
- Android 10+ · Windows 10+ · Chrome required for downloads.
