# Sara — Personal Assistant (`com.sara.ai`)

Native Android voice assistant built with Kotlin, Jetpack Compose, and Material 3.

## App Identity
- **App Name:** Sara
- **Package Name (`applicationId`):** `com.sara.ai`
- **Min SDK:** 24 (Android 7.0)
- **Target / Compile SDK:** 37
- **Java / Gradle:** JDK 21, Gradle 9.3.1, AGP 9.1.1

## Build APK Automatically (Zero Manual Config)
This repository is ready for **GitHub Actions** and **GHbuilder** (`https://ghbuilder.web.app`):
1. Push this repository to GitHub.
2. Open **Actions → Build Sara APK** (or connect the repo in **GHbuilder**).
3. Download the generated APK (`Sara-com.sara.ai-debug.apk` or signed release APK when signing secrets are configured).

No API keys are required during build — users paste their own **Gemini**, **ChatGPT (OpenAI)**, or **Claude (Anthropic)** API keys directly inside the app's **AI Vault** (encrypted locally with Android Keystore).

## Features
- Multi-provider AI Vault (Gemini, ChatGPT, Claude) with automatic busy-model fallback, custom priority ordering, and 2-minute cooldowns.
- Local Room Database memory with JSON export/import backup.
- Live animated Sara voice orb & equalizer soundwave driven by microphone RMS level.
- Telegram-style circular reveal transition between Light (default) and Dark modes.
- Draggable background Floating Top Capsule, Quick Settings Tile, and on-demand Screen Share Vision (`Auto`, `Image`, `Text OCR`).
- Bilingual English (default) & Bengali UI and voice (STT/TTS).
- Optional hands-free `"Hey Sara"` wake word, haptic feedback, and configurable `Ask first` / `Direct execute` policy.
