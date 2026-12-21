# Parallax · Android browser

Personal, local-first browser. Kotlin, Compose and Android System WebView. Engine updates come from the device provider on supported phones with automatic updates enabled. App fixes still require new builds. No account or server required. No Astra subagents.

## Agreed interaction design

iOS 26 Safari-inspired minimalism. One floating translucent bottom address pill with separate circular controls. No top toolbar or news feed. Arc-style horizontal tab cards with adjacent pages visible. Preserve Android back and system gestures. Proposed details below can change after device testing.

## Delivery sequence

Work in order. Each phase ends with the listed check. Mark implementation and device verification separately in [PROGRESS.md](PROGRESS.md). Record blockers and next steps after each milestone. Never mark an engine capability tested just because its API exists.

1. **Browsing foundation** — reproducible debug APK, safe URL/search input, WebView lifecycle, title/domain, loading progress, stop/reload, Android back and forward. Test URL parsing, build and smoke-test real links, redirects and TLS failures.
2. **One-handed UI and tabs** — floating controls, focused search with keyboard, horizontal card pager, create/select/close, last-tab behaviour. Add snapshots, swipe up for overview, horizontal toolbar swipe, long-press copy/paste, scroll collapse, pull to refresh and reduced motion. Check with keyboard, rotation, gesture navigation, screen reader and large text.
3. **Local data** — Room for history, favourites, bookmarks and normal tabs. DataStore for preferences. Restore after process death, bound live WebViews, archive idle tabs. Test offline relaunch and deletion. Add configurable search engines, optional remote suggestions, wallpaper and optional recents. Consider Arc export import, groups and pinned tabs.
4. **Appearance and site controls** — bottom action sheet, system/light/dark UI, website theme preference, optional algorithmic darkening with site exceptions. Verify sites with and without native dark CSS, contrast and opaque fallback. Test blur performance before adopting it.
5. **Privacy** — integrate maintained ad and tracker filtering with automatic list refresh, last-good fallback, per-site pause and cosmetic rules. Evaluate EasyList, EasyPrivacy and optional annoyance/cookie lists for licensing and compatibility. Test false positives, redirects, offline and broken updates. Isolate private profiles, disable persistence and previews, verify cookies/storage never cross modes and clear browsing data.
6. **Android integration** — downloads, file picker, camera, microphone, location, per-origin permission controls, fullscreen media, pop-ups, external links, default browser role, share, autofill, desktop mode, find in page and favicon caching. Test grants, denial, malicious intents, uploads, video and password manager on phone.
7. **Daily use gate** — test Safe Browsing, certificate errors, URL spoofing, renderer crashes, memory pressure, network loss, battery and accessibility. Review app signing and upgrade path. Only recommend as default after real-device checks.
8. **Optional** — reader mode, translation, QR scanning, spaces, sync and AI only as needed. Chrome extensions out of scope.

## WebView baseline to regression-test

- [ ] HTML/CSS, Blink, V8 JavaScript, scrolling, zoom and text selection
- [ ] Cookies, sessions, local storage, IndexedDB and HTTP cache
- [ ] HTTPS, certificate handling and provider updates
- [ ] Audio/video, native site dark styles and navigation history

WebView supplies rendering and callbacks. Parallax owns browser state, user controls and permission decisions. Filtering is best effort. Never bypass certificate errors or expose a native JavaScript bridge to arbitrary pages.
