# Parallax

Personal Android browser using Kotlin, Compose and the system WebView. See [plan](PLAN.md) and [verification log](PROGRESS.md). Development build only. Keep your regular default browser until phone checks pass.

## Build

Use JDK 21, Android SDK 36 and a local SDK path in local.properties. Run:

    ./gradlew testDebugUnitTest assembleDebug assembleDebugAndroidTest

The debug APK is in app/build/outputs/apk/debug. Updates require the same signing key. Keep the debug key local. A future release signed with a different key requires migration or a separate package. Do not uninstall a build containing important tabs without backing up first.

## Test

The guarded `scripts/cloud-acceptance.py` defaults to a no-device dry run. Run native acceptance only on an explicitly nominated disposable offline Android 14/API 34 x86_64 emulator, using exact built app/test APK hashes and source commit. It checks signing and actual launcher resolution, installation, repeated starts, native interactions and evidence. `--self-test` exercises pure script guards without a device. Existing scripts remain for development; never execute them against a personal phone or real browser data. This revision is a development candidate until the exact final native gate passes.

## Data and privacy

Normal browsing records URLs and titles locally. Cold restore reloads URLs. Private browsing on Android 9+ uses a dedicated secure process with its own WebView storage. The address editor's eye switches between regular and isolated private tasks without carrying the typed draft or normal history. Use End private session explicitly to close and clear the private task; switching back to normal retains a live private session only while Android keeps that process alive. Crash residue can remain until normal browsing resumes or another private session starts.

Google is the initial search engine. Native autocomplete uses local saved and visited pages only (optional Local suggestions setting). The explicit search row is the typed query, not a Google prediction. There is no undocumented remote autocomplete request or background keystroke service; private search does not query the ordinary library. The selected search provider still receives a deliberately submitted query. Normal launches fetch [EasyList and EasyPrivacy](https://easylist.to/) from the EasyList authors when due. Only simple domain, third-party domain and cosmetic rules are used. [List licences](https://easylist.to/pages/licence.html). The browser does not sync your data or use a cloud account.

## Passwords and autofill

Open **Settings → Passwords and autofill** to see whether Android Autofill is available and on. **Open Android Settings** is a shortcut; search there for “passwords” or “autofill” to choose a provider. To view or edit saved entries, use your provider’s own authenticated screen. Parallax does not implement a password vault, read or export stored credentials, or change your provider. Normal WebViews remain eligible for [Android Autofill](https://developer.android.com/reference/android/view/autofill/AutofillManager); private WebViews opt out.

[WebView Credential Manager](https://developer.android.com/identity/sign-in/credential-manager-webview) needs a verified association with the website the app owns. It is not a browser-wide viewer for arbitrary sites and is not enabled by this shortcut. Whether a particular provider fills a particular website depends on that provider and page.

## Icons

The controls use [Hugeicons Stroke Rounded](https://hugeicons.com/free-icons) from `@hugeicons/core-free-icons` 4.5.1. The toolbar and menu icons are native Android vectors converted from the 4.5.1 free pack (new additions pinned to [upstream commit cfb6a876](https://github.com/hugeicons/hugeicons/commit/cfb6a87635f19eb8c008a95f67806183fba52552)); their original 1.5-unit stroke is preserved. The four original, reference-led launcher marks (Penumbra, Rift, Fold, Beacon) are independent of Hugeicons. Penumbra is the default; Android 13+ can atomically switch among the in-app alternatives without disabling the browser's real activity. Earlier Android versions show an honest one-default fallback. Launcher caches or system splash/app-info icon may not reflect the selected variant immediately. The [upstream MIT notice](app/src/main/assets/licenses/hugeicons-core-free-icons.md) is included in the APK.
