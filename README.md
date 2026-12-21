# Parallax

Personal Android browser using Kotlin, Compose and the system WebView. See [plan](PLAN.md) and [verification log](PROGRESS.md). Development build only. Keep your regular default browser until phone checks pass.

## Build

Use JDK 21, Android SDK 36 and a local SDK path in local.properties. Run:

    ./gradlew testDebugUnitTest assembleDebug assembleDebugAndroidTest

The debug APK is in app/build/outputs/apk/debug. Updates require the same signing key. Keep the debug key local. A future release signed with a different key requires migration or a separate package. Do not uninstall a build containing important tabs without backing up first.

## Test

Use a disposable Android 14 Google APIs x86_64 AVD named Parallax34 on port 5560. Start it with the SDK emulator, then run scripts/emulator-check.sh. The tests modify the emulator browser's data. The restart script requires a blank tab and networking initially enabled.

## Data and privacy

Normal browsing records URLs and titles locally. Cold restore reloads URLs. Private browsing on Android 9+ uses a dedicated process with its own WebView storage. Use End private session to close it. Backgrounding keeps the session alive. Crash residue can remain until normal browsing resumes or another private session starts.

Google is the initial search engine. Remote suggestions are off unless enabled. Normal launches fetch [EasyList and EasyPrivacy](https://easylist.to/) from the EasyList authors when due. Only simple domain, third-party domain and cosmetic rules are used. [List licences](https://easylist.to/pages/licence.html). The browser does not sync your data or use a cloud account.

## Passwords and autofill

Open **Settings → Passwords and autofill** to see whether Android Autofill is available and on. **Open Android Settings** is a shortcut; search there for “passwords” or “autofill” to choose a provider. To view or edit saved entries, use your provider’s own authenticated screen. Parallax does not implement a password vault, read or export stored credentials, or change your provider. Normal WebViews remain eligible for [Android Autofill](https://developer.android.com/reference/android/view/autofill/AutofillManager); private WebViews opt out.

[WebView Credential Manager](https://developer.android.com/identity/sign-in/credential-manager-webview) needs a verified association with the website the app owns. It is not a browser-wide viewer for arbitrary sites and is not enabled by this shortcut. Whether a particular provider fills a particular website depends on that provider and page.

## Icons

The controls use [Hugeicons Stroke Rounded](https://hugeicons.com/free-icons) from `@hugeicons/core-free-icons` 4.5.1. Add 01, Cancel 01, More Vertical, View and View Off are converted to native Android vectors with their original 1.5-unit stroke. The [upstream MIT notice](app/src/main/assets/licenses/hugeicons-core-free-icons.md) is included in the APK.
