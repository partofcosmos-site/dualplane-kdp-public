# DualPlane KDP Pulse (Public)

An Android app and home-screen widget set for checking Amazon Kindle Direct Publishing (KDP) royalties, KENP page reads, and payouts without opening a desktop browser every time.

## What it does
- **On-device KDP sync**: Signs in directly to Amazon KDP inside an Android WebView with `AutofillManager` support (works with Bitwarden and other password managers). Cookies stay on your phone.
- **Payout calculator**: Converts USD, EUR, GBP, and INR royalties into estimated bank payouts after tax withholding and Amazon's EFT FX spread.
- **Desktop KDP browser**: Built-in 1366px desktop-viewport WebView for Dashboard, Payments, Orders, KENP Read, Royalties, Bookshelf, and Marketing, with zoom presets and one-tap sync.
- **Optional AI assistant (BYOK)**: Hook up your own Gemini API key or any OpenAI-compatible local/self-hosted endpoint to ask questions about your sales numbers. Works offline with basic math fallback if you leave AI unconfigured.
- **Home-screen widgets**: Compact (4x2), Pro (4x4), and FX Ticker (4x1) widgets.

## Build & setup
1. Build the APK with `./gradlew assembleRelease` (or use the GitHub Actions workflow).
2. Install on Android 8.0+ (API 26+).
3. Go to **FX & Sync -> KDP Session** and sign in to Amazon KDP. If you use Bitwarden, add `androidapp://com.dualplane.kdp` as an extra URI on your Amazon KDP login item so autofill picks it up in the WebView.
4. Optionally add a Gemini API key or OpenAI-compatible gateway URL under **FX & Sync -> Agentic AI Routing**.

## Privacy
All KDP session cookies, cached sales numbers, and API keys stay local on the device. Nothing is sent to any third-party server by default, and this public repo has no hardcoded endpoints or keys.

## License
MIT ([LICENSE](LICENSE))
