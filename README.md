# DualPlane KDP Pulse (Public Edition)

An open-source, Material 3 Expressive Android companion app and home-screen widget suite for **Amazon Kindle Direct Publishing (KDP)** authors.

## Features
- **Live On-Device KDP Session Sync**: Authenticates directly with Amazon KDP inside an on-device WebView with Android `AutofillManager` support (Bitwarden / password manager compatible). Zero credentials leave your phone.
- **Money-to-Bank Waterfall**: Converts gross USD/EUR/GBP/INR royalties into expected bank payouts with tax withholding and Amazon EFT FX spread modeling.
- **Full Desktop KDP Studio**: Persistent 1366px desktop-viewport KDP browser (Dashboard, Payments, Orders, KENP Read, Royalties, Bookshelf, Marketing) with zoom presets, fullscreen mode, one-tap Harvest Sync, and AI Inspect.
- **Autonomous Agentic AI Strategist (BYOK)**: Built-in multi-tool KDP analyst supporting **Direct Gemini API keys** or any **self-hosted OpenAI-compatible gateway** (such as OmniRoute), with an offline quantitative math fallback.
- **Home-Screen Widgets**: Compact (4x2), Pro (4x4), and Live FX Ticker (4x1) dark obsidian widgets.

## Quick Start
1. Build with Gradle (`./gradlew assembleRelease` or push to GitHub Actions).
2. Install the APK on Android 8.0+ (API 26+).
3. Open **FX & Sync -> KDP Session** to sign in to Amazon KDP (tip: for Bitwarden autofill inside the embedded KDP WebView, add `androidapp://com.dualplane.kdp` as an extra URI on your Amazon KDP vault item).
4. *(Optional)* Add your own Gemini API key or self-hosted OpenAI-compatible gateway URL in **FX & Sync -> Agentic AI Routing**.

## Privacy & Security
- All KDP cookies, synced sales data, and optional AI keys stay strictly local on your device.
- This public edition contains zero hardcoded personal endpoints, private hostnames, or API keys.

## License
MIT License — see [LICENSE](LICENSE).
