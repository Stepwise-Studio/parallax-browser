# Parallax acceptance audit

This is the current assessment against [PLAN.md](PLAN.md). [PROGRESS.md](PROGRESS.md) contains the chronological evidence. Phone means the test handset, Android API 37. Emulator means Parallax34, Android API 34. Tests span incremental builds. A pass applies only to the behaviour named.

## 1 · Browsing foundation

| Deliverable | Implementation | Evidence and verdict |
|---|---|---|
| Rebuildable APK and installation | Gradle wrapper, app module | Pass, debug builds installed over earlier versions on phone |
| Address parsing, search and URL safety | Address.kt, HTTPS upgrade and scheme restrictions | Pass for tested inputs, including rejected file and JavaScript URLs on phone and userinfo in JVM tests |
| Real page rendering, domain, title | WebView, toolbar and preview titles | Pass on phone, example.org and IANA |
| Progress, stop and reload | Page state and WebView actions | Pass on phone, delayed request canceled, UUID changed on reload |
| Back, forward and hyperlinks | BackHandler and page menu | Pass on phone |
| Redirects and TLS failures | HTTPS navigation and explicit SSL cancellation | Pass on phone, two redirects and untrusted localhost certificate |
| Background and resume | Lifecycle observer | Pass on phone, same UUID and pause/resume log |

## 2 · One-handed UI

| Deliverable | Implementation | Evidence and verdict |
|---|---|---|
| Floating address pill and separate buttons | Compose controls with gradient and border | Phone pass for layout, no live refraction |
| Focus, keyboard and cancellation | Selected URL and IME dismissal | Phone pass, Back and outside tap |
| Input selection colours | Shared app-editor ink, fill, caret and handles without webpage CSS changes | JVM contrast and range checks passed; Android 14 address editor rendered both selected colors and preserved caret editing in both themes. Real-device drag-handle visuals not assessed |
| New-tab search drawer | Focused search, explicit blank tab, and accessible private eye | Android 14 verified keyboard, Back, discarded drafts and normal submission; the submitted private URL entered the isolated activity and did not appear in normal history |
| Browser control icons | MIT Hugeicons 4.5.1 native vectors; consistent 1.5-unit strokes and 48dp targets | Android 14 checked resource rendering and clipping, accessibility labels, button dimensions and new-tab touch; upstream notice verified inside debug APK |
| Snapshots, horizontal cards and create/select/close | HorizontalPager with previews of live tabs | Phone pass including last-tab replacement. Evicted pages use text fallback |
| Swipe up and sideways | Direction and threshold checks | Phone pass at boundaries and on short gestures |
| Copy, paste, paste and go | Explicit clipboard menu | Phone pass |
| Collapse and refresh | Directional scroll state removes or restores all three toolbar controls; swipe refresh unchanged | Floating controls and restored address/IME/tab swipe verified on Android 14 emulator. Earlier phone check confirmed refresh, UUID changed |
| Motion, rotation and navigation | Compose animation scale, rotation config, Back | Phone pass including 0x and edge swipe |
| Screen reader and large text | Labels, focus and adaptive prompt | Partial, TalkBack focus and 180% text seen, spoken output not audited |
| Toolbar reliability | Fullscreen exit and blank editor reset | Partial, original intermittent issue not reproducible. Recovery test passed |

## 3 · Local data

| Deliverable | Implementation | Evidence and verdict |
|---|---|---|
| History, favourites, bookmarks and deletion | Room Link records | Phone pass for save, restart and removal |
| Dedicated browsing history | Local date groups and search over existing history-only Room records; explicit clear confirmation | Android 14 checked reopen, empty searches, both delete paths, same-URL bookmark preservation, and private exclusion. Unit-tested local midnight and ordering |
| Restore order, selection and normal URLs | Room Tab records | Phone restart pass and automated offline emulator pass. No form or navigation stack restoration |
| Bound live pages and archive idle tabs | Four live WebViews after selection settles, 30 days on startup | Partial, archive boundary JVM-tested, no prolonged eviction test |
| Preferences and search engines | DataStore, Google, DuckDuckGo, Bing | Engine switching emulator-tested, search routing unit-tested |
| Dedicated Settings | Grouped switches and radio choices backed by the existing keys, including host controls | Android 14 checked state after activity recreation, host-specific keys, Clear data cancellation and safe return to the prior page |
| Optional remote suggestions | Off by default, Google endpoint | Implemented, network availability unverified |
| Wallpaper and recents | Three gradient choices, optional recent history | Implemented, no photo import or dedicated device test |
| Arc import, groups, pinned tabs | Not implemented | Consideration only in plan |

## 4 · Appearance

| Deliverable | Implementation | Evidence and verdict |
|---|---|---|
| Page action sheet | Compose bottom sheet | Phone pass |
| Continuous status edge | WebView renders beneath Android status icons; rendered-window sampling or contrast shade | Android 14: light/dark portrait strip pixels; dark-page landscape icon tone and viewport. Both sequences exercised tall-cutout emulation. Secure windows use shade without sampling. Real-device variety not verified |
| Independent UI and site themes | System, Light and Dark | Phone pass on example.org, CSS media preference emulator-tested |
| Algorithmic darkening, per-site exceptions | Feature-gated WebSettingsCompat | Partial, visual effect on sites without native CSS not established |
| Contrast, opaque fallback and live blur | Individually shaded controls over the full safe WebView area | Android 14 light/dark fixtures reached the bottom safe edge and final scrollable links accepted a real tap. Hardware appearance and unscrollable fixed footers were not tested; no separate opaque mode or blur benchmark |

## 5 · Privacy

| Deliverable | Implementation | Evidence and verdict |
|---|---|---|
| Ad and tracker rules | EasyList and EasyPrivacy domain subset, simple cosmetic selectors | Partial, phone request filter test passed, no claim for video ads, complex exceptions or service workers |
| Updates and offline fallback | Four-day launch refresh, atomic cache, bundled seed | Phone cache observed. Invalid-body and domain tests passed locally. Full failed-update field test pending |
| Site pause, redirects, false positives | Host switch and main-frame exemption | Toggle and main-frame test passed. Redirect chains under filtering and broader compatibility pending |
| List evaluation | EasyList authors credited, licences linked in README | Optional annoyance and cookie banner lists deferred |
| Private profile and previews | Separate Android 9+ process, secure window, memory-only library and suppressed previews | Emulator cookie and local storage isolation passed. Phone normal history unaffected |
| Abandoned session cleanup | File lock plus normal resume and private startup cleanup | Phone crash and concurrent live session checks passed. Files can remain while neither process runs |
| Clear browsing data | Separate history and cookies, WebStorage and cache actions | History deletion phone-tested. Comprehensive deletion including active sessions unverified |

The follow-up filter test waited for the full downloaded cache. It verified the seed remained active and matched a third-party rule. Four ad and tracking hosts were blocked, four benign or lookalike names were allowed. Same-suffix handling is conservative and does not implement the full public suffix list.

## 6 · Android integration

| Deliverable | Implementation | Evidence and verdict |
|---|---|---|
| Downloads | DownloadManager confirmation | Emulator saved a 136-byte file. No authenticated download support demonstrated |
| Uploads | System file picker | Phone selected a generated document, local page read exact text, temporary file deleted |
| Camera | Origin check and Android permission | Phone pass, synthetic denial plus real one-time video track. Grant expired |
| Microphone | Origin check, audio recording and routing permissions | Phone pass after fixing NotReadableError. Real one-time track stopped, grant expired |
| Approximate location | Coarse permission and origin check | One-time callback passed on phone, grant expired. No coordinates recorded |
| Per-origin controls | Current HTTPS origin checked on prompt and result | Phone denied unrelated origins. No persistent site permission dashboard |
| Fullscreen media | Custom view and Back | Phone pass, muted local H.264 playback and fullscreen renderer recovery |
| Pop-ups | Gesture-gated HTTPS tab routing | Implemented, complex window flows unverified |
| External links and malicious intents | Web link intent filters, restricted app schemes with confirmation | Incoming links phone-tested, telephone denial and origin rejection emulator-tested |
| Default role | Activity Result API | Chooser emulator-tested. Bare Browser stays default on phone |
| Share, desktop mode, find | Android chooser, UA switch, WebView matches | Emulator pass for chooser, mode control and two matches. Nothing shared |
| Autofill | Android WebView integration, excluded in private mode | Phone Google Autofill enabled with approval, empty local form eligible. Real saved credential insertion not tested |
| Favicon caching | 64-pixel in-memory icon per tab | Code present, no disk cache, no dedicated regression check |

## 7 · Daily use gate

| Deliverable | Implementation | Evidence and verdict |
|---|---|---|
| Safe Browsing | Enabled on WebViews | Phone setting verified. No threat interstitial test |
| Certificates and spoof resistance | Cancel TLS errors, show authority and port, truncate from left | Phone untrusted certificate pass, JVM misleading host tests. No independent security review |
| Renderer exit | Recovery UI, reload, popup and fullscreen cleanup | Phone forced exit and reload passed in normal and fullscreen cases |
| Network loss | Retain tab and saved links | Emulator offline relaunch passed. Uncached page content still needs connectivity |
| Battery and memory | WebView eviction, lifecycle and trim callbacks | See follow-up measurements below. A USB-powered smoke test cannot establish daily battery drain |
| Accessibility | Labels, text scaling and system motion | Original toolbar tested on phone. No full audit of new screens |
| Signing and upgrades | Existing debug signer and update path documented | APK updates installed in place. Release signing and migration still pending |
| Default use | Gate open | Keep current default pending broader testing |

## 8 · Optional tools

| Deliverable | Implementation | Evidence and verdict |
|---|---|---|
| Reader | Local extraction of article, main or body text with selection | Multilingual page verified on phone and emulator |
| Translation, QR scanning, spaces, sync, AI | Not implemented | Optional under the plan. No cloud account or API keys configured |
| Chrome extensions | Out of scope | No support claimed |

## WebView baseline

Rendering, JavaScript, scrolling, HTTPS, redirects, theme preferences, video and history have test evidence. Cookie and local storage separation were checked on the emulator. Pinch zoom, text selection behaviour, IndexedDB, cache freshness, audible playback and provider update delivery have no specific acceptance result. They are not marked complete solely because WebView offers them.

### Follow-up measurements

With 12 tabs, the main process reported 227,416 KiB PSS before background trim and 148,346 KiB afterward. Android reported a 104 ms hot return. Swiping to the prior tab restored the correct #tab5 address and rendered content. This is one sample and excludes separate renderer processes. Phone was USB powered, so sustained battery drain remains unmeasured.

Final installed APK SHA-256 matched the local debug artifact. Android confirmed all temporary permissions were no longer granted. Google Autofill remained selected and Bare Browser stayed default. Removed the test companion and verified one blank tab and zero saved link records after removing only the test records.

### Toolbar and menu redesign follow-up

Phone verified the left address pill, middle plus button, right overflow popup, Settings access, blue URL selection and swipe-up overview. Android 12+ uses a blurred sample of nearby page pixels after scrolling settles. Earlier entries describing a gradient-only toolbar and the three-dot button opening the bottom sheet are superseded. Dedicated settings and reading views still have their own panels.

### Backlog #9: provider-owned password access

The normal browser shows Android Autofill availability and an explicit system Settings shortcut. The private profile has neither this Settings path nor Autofill eligibility. Android or the user's chosen provider retains custody and authentication; no password store, password export, or arbitrary-site passkey integration was added. Android 14 [verified status, system launch/return and private exclusion](https://github.com/Stepwise-Studio/parallax-browser/actions/runs/50903552578) with a synthetic empty login form and no real account. Filling saved entries remains a provider/device check.

### Backlog #10: recent tabs

Card-body horizontal paging and upward dismissal are separate from the centered grip's reorder gesture. A move changes position without replacing the tab; close and move actions remain available to accessibility services. [Android 14 AOSP](https://github.com/Stepwise-Studio/parallax-browser/actions/runs/50913499269) verified both directions, durable order through Activity recreation, the active overview card and closure with synthetic tabs.

### Backlog #11 and integrated Android check

The start page has a responsive, original ASCII scene drawn on-device; its scheduling is bound to visibility, the foreground lifecycle and Android's motion setting. [Android 14 AOSP run 50916004862](https://github.com/Stepwise-Studio/parallax-browser/actions/runs/50916004862) passed 14 targeted checks on the same application tree, including compact real pixels in both motion modes, search and favourites, and integrated earlier backlog regressions. No physical-phone validation or complete legacy device suite is claimed.
