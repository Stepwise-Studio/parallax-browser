# Parallax progress

2026-12-21 · Plan recorded in [PLAN.md](PLAN.md). Empty starting directory. SDK 36 and JDK 21 available. No attached device or configured AVD.

- Phase 1 started. Added wrapper, app module, HTTPS navigation, input tests and bottom controls. First compile exposed mismatched Java/Kotlin targets, aligned to 17.
- Testing changed to USB phone the test handset (API 37). Stopped emulator setup before launch. Use physical device only.

- Phase 1 checkpoint. Three JVM tests passed. Debug APK installed and launched via USB. Typed example.org and verified rendered content. Low toolbar contrast and overlapping final link observed. Redirects, TLS error handling and forward navigation still need checks.
- Phase 2 started. Added horizontal cards, tab creation and closing, menu navigation, white foreground and reserved toolbar space. Device test exposed WebView parent reuse crash. Added explicit detach before reattachment. Retest required.

## Current checkpoint · 0.1 debug

- [x] Build and JVM checks, run with `./gradlew testDebugUnitTest assembleDebug` (3 tests). Install via `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
- [x] Fixed a second WebView callback crash by mounting web content separately from the blank state. Changed pager keys to Bundle-compatible UUID strings.
- [x] Latest APK tested on USB the test handset. Loaded example.org, inspected white controls, opened overview with rendered preview, created second tab, swiped both directions, selected original tab, scrolled to unobstructed final link, closed second and last tabs. Left app at clean start screen. Default browser unchanged.
- [x] Phase 1 search results verified on the test handset. Entered “android webview documentation” in the bottom address bar and saw Google results headed by Android Developers’ WebView API reference.
## Phase 1 · 15 of 15 phone checks passed across incremental builds on the test handset

- [x] 1. Debug APK built, installed and launched.
- [x] 2. Navigated to example.org.
- [x] 3. Google search results verified above.
- [x] 4. Address validation. javascript:void and file:///test both showed invalid input and kept the current page. Three JVM tests cover additional cases.
- [x] 5. Rendered example.org and Google.
- [x] 6. Example Domain card title and example.org toolbar host.
- [x] 7. Loading progress. Observed partial progress bar and cancel button on delayed httpbin request.
- [x] 8. Stop loading. Fixed stale loading state. Canceled an 8-second request and confirmed example.org and menu persisted beyond the delay.
- [x] 9. Reload. Reload changed the httpbin UUID from 15bcb4ed to 632e161a.
- [x] 10. Android back. System Back returned from httpbin to example.org.
- [x] 11. Forward. Menu Forward restored the same UUID page.
- [x] 12. Follow link. Learn more on example.org opened IANA Example Domains with www.iana.org in the toolbar.
- [x] 13. Redirects. Two HTTP redirects over HTTPS landed on the httpbin GET endpoint.
- [x] 14. TLS failure. USB test with a self-signed localhost certificate. Saw connection blocked warning and original example.org page. No trust changes.
- [x] 15. Background lifecycle. Home and return logged WebView ON_PAUSE then ON_RESUME in PID 32094. Same e06dcd2c UUID remained visible.

## Phase 2 · One-handed browsing

Phone checklist complete across incremental builds. Final debug APK installed. Three JVM tests passed. Restored both original URLs, TalkBack off, font scale 1.0, portrait and animation settings restored. Clipboard test copied example.org. No audio capture or live webpage blur.

- [x] Floating controls, keyboard search, preview cards, horizontal pager, create/select/close and last-tab behaviour verified in earlier the test handset checks.
- [x] Swipe up on address bar for overview. the test handset opened Example Domain preview. Short drag stayed on page, tap selected URL and opened keyboard.
- [x] Swipe sideways on address bar to change tabs. the test handset switched IANA to Example Domain and back. Extra swipes at both ends stayed put. Swipe up still opened overview.
- [x] Long press to copy or paste. Copied example.org, pasted in blank tab without navigating, then Paste and go loaded it on the test handset.
- [x] Collapse toolbar on scroll. Scrolled down IANA to compact host then reversed to restore controls on the test handset.
- [x] Pull to refresh. Top-edge pull on the test handset changed httpbin UUID from a5de02e0 to 73ecbd9b.
- [x] Keyboard dismissal and focus. Fixed lingering focus. Tap selected URL. Back and outside tap both restored toolbar without leaving example.org.
- [x] Reduced motion and transition polish. Phone frame captures at 3x and 0x confirmed overview scale animation and immediate reduced-motion state. Restored setting.
- [x] Rotation. Portrait to landscape and back kept UUID 509af001 and visible controls. Restored portrait.
- [x] Android gesture navigation. Physical left-edge swipe returned from example.org to original UUID with system gesture mode 2.
- [x] Screen reader. Verified labels with UIAutomator and TalkBack focus on tabs button and overview heading. Service disabled after test. Speech audio not captured.
- [x] Large text. Retested at 180% after shortening clipped prompt. Search, count, cards and buttons fit. Restored 100%.
- [x] Glass appearance and contrast. Visual check on dark start and light IANA pages, both toolbar sizes, page menu and 180% text. Shading and rim highlights only. Live blur evaluation remains Phase 4.

## Later phases


## Remaining work · emulator track

Phone testing paused by request. All subsequent checks target Parallax34 on emulator-5560. No change to default browser, physical device or signing identity.
- [x] 3. Core local data and restoration (emulator evidence below)
- [x] 4. Appearance and site controls
- [ ] 5. Filtering and private sessions implemented, wider site checks pending
- [ ] 6. Android integration implemented, phone checks pending
- [ ] 7. Reliability checks
- [x] 8. Local reader verified. Other optional tools deferred.

### Phase 3 build checkpoint
Room and DataStore compiled. Tabs retain URLs, titles, ordering and selection. Inactive tabs older than 30 days move to Archive at launch. Four live WebViews maximum after selection settles. Favourites, bookmarks, history, gradient backgrounds and opt-in Google suggestions are available. URL restoration does not restore form data, navigation stacks or offline page bodies. JVM suite and both APK builds passed. Emulator image download in progress. Run scripts/emulator-check.sh only on the dedicated Parallax34 AVD.
- Emulator Parallax34 successfully booted on Android 14 with WebView 113. Room transaction, history deletion, bookmark removal and engine selection instrumentation passed. Five local JVM checks passed. First restart script encountered a focused menu after simulated Enter, adjusted the harness to dismiss it before looking for the domain.
- Phase 3 restart: after force-stop with emulator airplane mode enabled, example.org tab and Remove from Bookmarks action survived. Manual removal changed it back to Add to Bookmarks. The Python run was interrupted after restart, final checks were by screenshots. Airplane mode disabled. Session restore is URL based. Groups, pinning and Arc import are deferred ideas. Remote suggestion availability and eviction stress not verified.

### Phase 4
Bottom sheet, separate app and web System / Light / Dark, optional algorithmic darkening and per-host exception settings built. Android 14 instrumentation verified light and dark prefers-color-scheme and screenshots verified independent switching on example.org. Switching web theme reloads the active web view, losing form state. Chose shaded toolbar fallback. No live blur performance claim.

### Phase 5
- [x] Emulator filter update downloaded a 3.5 MB cache. Unit tests passed for domain boundaries, simple exceptions, constrained cosmetic selectors and invalid refresh data. Four-day refresh on normal launch. Uses only plain domain rules and up to 800 simple selectors. Complex exceptions, video ads and service-worker traffic are not covered. Optional annoyance and cookie banners deferred to limit breakage.
- [x] Tested a temporary local HTTPS-origin fixture on emulator. Normal and private WebView cookie databases contained distinct sample values, and local storage showed distinct markers. Normal reload still saw normal values. Fixture source removed. Private activity runs in a dedicated process on Android 9+, with secure window, no tab previews, in-memory database and separate WebView directory. Private data can exist on disk during the session or after a crash until cleanup. Explicitly use End private session.
- [ ] Full offline refresh, real-site blocking regressions, permission and phone verification remain.

### Phase 6
Compiled browser intents, share sheet, find text, desktop mode, DownloadManager, Android document selection, per-request media and coarse location prompts, external link confirmation, in-memory favicons, fullscreen view handling and user-gesture popup routing. On emulator, VIEW opened example.org in a new tab, Find reported two matches, Share opened Android chooser without sending and Desktop switched to Mobile option. Initial default-role request returned no chooser. Log showed missing caller, switched to Activity Result API. No browser role changed.
- Default role chooser test now passes and Chrome retained role. Controlled Android test fixture exercised document picker cancellation plus microphone, camera, location and telephone confirmation denials. Picker test moved before dialog tests for reliable focus. Private process exit removed the isolated directory. Password manager, actual upload, media hardware and real-world site compatibility remain phone checks.
- Download confirmation saved a 136-byte httpbin response as parallax-check.json in the test emulator. No physical phone changed.

### Phase 7
Safe Browsing setting and renderer termination/recreation passed in emulator instrumentation. Long hosts truncate at the start and retain port. Regression suite pending after picker timing fix. Real phone gate remains open.

### Phase 8 · Local reader
Reader extracts selectable text from article, main or body, limited to 80,000 characters. Verified on example.org with multiple scripts and right-to-left text. It is a plain text view. Translation, QR scanning, spaces, sync and AI remain optional and have not been added. No cloud services configured.

### Regression checkpoint
Debug APK built, eight JVM tests and six Android instrumentation tests passed together on Parallax34 including permission denials, picker, role, native theme, Room, search preferences and actual WebView renderer termination and recreation. Phone verification still required before daily use. Signing remains the existing debug configuration, see README.md for upgrade notes.

Final emulator rerun: scripts/restore-check.py completed including offline restart, bookmark removal and airplane mode reset. Fixed memory trim constant, activity lookup and preference collection lint errors. Updated picker test to navigate from a new tab and synchronize Compose before checking WebView. Final build, all 8 JVM tests and all 6 instrumentation tests passed. Lint reports 0 errors and 36 warnings. Emulator shut down to release resources.

Remaining phone checks: permission grants and uploads, media, autofill, battery, sustained memory pressure, private session cleanup after crashes, website filtering regressions and accessibility of new controls. Do not switch the default browser before these checks.

## the test handset · returning phone checks
Installed updated APK over previous build. Found one blank tab at launch. Phase 3: bookmarked and favourited example.org, created a second tab, force-stopped and relaunched. Selected tab and both tabs restored. Favourite on start, original URL and both saved states verified. Removed test saves and checked History.
Phase 4: switched app and example.org through Light and Dark on phone. Restored both to System. Verified test history row removed.
Phase 5 phone: 3.5 MB filter cache loaded, site toggle off then restored. Private IANA visit stayed out of normal history. Simulated private process death left its directory. Next private launch removed it and opened a fresh blank session. Explicit End private session removed the directory. Crash residue until next private start remains a privacy limitation.
Phone instrumentation confirmed the active rules block a doubleclick.net subresource and leave main-frame requests alone. Used ActivityScenario after the older Espresso runner hit a missing InputManager method on API 37.
Phase 6 phone: local muted H.264 playback reached nonzero playback time in fullscreen and exited via Back.
Phone file picker: generated a temporary text document, selected by exact unique filename. Page read exact expected bytes. Deleted in finally block. No upload to an external service.
Phone broker: synthetic cross-origin and unsupported resource requests rejected, matching-origin microphone and camera prompts canceled successfully. No sensor data read or lasting grants. No user credentials exercised.
Phase 7 phone: initial fixture failed to delegate renderer termination. Fixed test client delegation, then verified Safe Browsing enabled, forced renderer termination, recovery prompt and WebView recreation via Reload page.
Phase 7 follow-up: toolbar unresponsive once immediately following instrumentation. Force-stop and relaunch restored interaction. Cold external launch did not reproduce. Android accepted COMPLETE memory trim while backgrounded. Hot resume, History deletion and search tap worked. No sustained memory or battery claim.
Phase 8: Reader displayed multilingual text on example.org. Removed test companion APK, temporary document, test history, bookmarks and tabs. Left one blank tab. Bare Browser remains default. Build and lint tasks passed. The four older Compose instrumentation suites are emulator checks only. New DeviceCheck tests passed individually on phone (filtering, media, document, broker, recovery). Outstanding: actual sensor grants, live password manager, broad ad-block compatibility, long-running battery and memory use, and the intermittent toolbar issue.

## Follow-up fixes and acceptance audit
Toolbar: added defenses against fullscreen overlays surviving renderer loss and incoming links, reset editor when leaving blank state and handled popup renderer failure. DeviceCheck.fullscreenRecovery passed before and after changes on the test handset. Page menu after instrumentation also passed. Original single freeze remains unconfirmed.
Private cleanup: normal activity now attempts removal on every resume under an OS file lock held by the private process. Phone test: same private directory survived switching to normal while private process alive. Killed only Parallax private process in foreground, normal activity resumed, only app_webview remained within two seconds.
Camera: device.test temporary camera request produced a video track and immediately stopped it. Android reported ONE_TIME then granted=false after app stop.
Microphone: reproduced NotReadableError despite ONE_TIME grant. Log required MODIFY_AUDIO_SETTINGS, added manifest permission. Retest started and immediately stopped audio track, verified RECORD_AUDIO returned to granted=false.
Approximate location: one-time device.test callback succeeded, no coordinates accessed by test. Android confirmed all three sensitive grants expired.
Filter refresh bug fixed: preserve seed and add simple third-party rules, including 5380 lines from downloaded lists. Phone test waited for full cache, blocked four ad or analytics hosts, allowed four benign hosts, checked main-frame exemption. Private process now reads existing cache without making refresh requests.
Autofill: an unavailable provider left AutofillManager disabled. After the device owner selected an active provider, retest on an empty local login form passed enabled manager and WebView eligibility. No saved credentials accessed.
See [phase acceptance audit](PHASE_AUDIT.md) for current status, superseding earlier pending lists. Phone 12-tab trim and previous-tab restoration passed. One unreplicated toolbar freeze, long-duration battery behaviour, actual credential insertion and compatibility gaps are not closed. Final build and JVM tests passed, lint 0 errors and 36 warnings. Installed debug APK hash verified. Temporary permissions expired and test companion removed.

### Toolbar redesign
Installed the requested Emil Kowalski, Stageshow, transitions.dev and Taste skill packages in the project. the test handset verified the near-black controls, left address field, middle plus button, right-side anchored overflow, ordinary Settings access, swipe-up tab overview and blue URL selection. Frost blurs a downsampled strip of nearby page content after scrolling settles on Android 12+. The solid surface is used for empty tabs, private sessions and older Android. Page bottom spacing is preserved so links remain reachable. Build and nine JVM tests passed. Lint reported zero errors and 37 warnings. Test tabs and the IANA history entry were removed.

The next design pass is recorded in [UI_BACKLOG.md](UI_BACKLOG.md). It starts with the transparent toolbar container and tracks phone checks for each item.

### UI follow-up #1: transparent bottom controls

Removed the reserved bottom strip for web content. The shared toolbar container is transparent, its controls keep individual frost, and the toolbar clears at the bottom of a scrollable page before restoring when scrolling away. The Android 14 hosted [regression run](https://github.com/Stepwise-Studio/parallax-browser/actions/runs/50864948455) verified that light and dark fixtures reach the lower safe edge, that a physical emulator tap activates the final link on each, and that the controls reappear at the top. JVM tests, lint and both debug APK builds passed on app source `a2c71c0`. This did not validate hardware appearance, fixed footers on non-scrolling pages, or late document growth without a scroll event.

### UI follow-up #2: whole-toolbar scroll behavior

Downward page scrolling now removes the address, new-tab and menu controls together; reverse scrolling or returning to the top restores all three. Active editing, menus and loading indicators stay available. Android 14 [CI run 50870073664](https://github.com/Stepwise-Studio/parallax-browser/actions/runs/50870073664) verified intermediate-page hiding, reverse/top restoration, accessible click semantics, focused input with the software keyboard, a swipe into tab overview and the earlier light/dark last-link test. Each test began with a cleared synthetic app state. JVM tests, lint and both debug APK builds passed on `c0d1d46`. Physical-phone and spoken TalkBack output remain untested for this update.

### UI follow-up #3: continuous top edge

Web content now extends behind the transparent Android status bar while keeping the side cutout and bottom safe areas. App-only screens retain their top inset. Status icon tone follows a small sample of the rendered app window; mixed or unavailable samples use a fading contrast shade. Secure windows are not sampled. Android 14 [CI run 50878617454](https://github.com/Stepwise-Studio/parallax-browser/actions/runs/50878617454), attempt 2, checked the rendered light and dark strip colors and icon contrast in portrait, then the dark page’s icon tone and viewport in landscape. The sequence passed both with a simulated tall cutout and without it, together with both previous toolbar interaction tests. JVM tests, lint and both debug APK builds passed on `374bc17`. Physical cutout hardware and contrast through rapidly animated pages have not been checked.

### UI follow-up #4: Hugeicons for browser controls

The plus, cancel/close and vertical menu glyphs are native 24-unit Android vectors from Hugeicons Free Stroke Rounded 4.5.1, retaining their original round 1.5-unit stroke and the upstream MIT notice. The app does not need the icon library at runtime. The controls keep their accessible labels with an explicit 48dp action size. Android 14 [CI run 50884282390](https://github.com/Stepwise-Studio/parallax-browser/actions/runs/50884282390) confirmed the notice was present byte-for-byte in the APK, the vectors rendered without clipping, the measured targets and labels were present, the actual add-tab touch worked, and the #2 toolbar regression still passed. JVM tests, lint and both debug APKs passed on `21f7182`.

### UI follow-up #5: browser input selection colours

The address and Find fields now use shared blue ink, caret and handles over a separate subtle selection fill. The app colors its own inputs instead of overriding webpage CSS, and moving the Find caret does not repeat the content search. Selection contrast is 5.23:1 in light mode and 5.46:1 in dark mode. Unit tests covered the caret/handle palette and reversed selection offset mapping. Android 14 [CI run 50887620789](https://github.com/Stepwise-Studio/parallax-browser/actions/runs/50887620789) used Ctrl+A to measure actual address selection background and glyph pixels in both themes, then moved the caret with arrow keys and inserted a character. The earlier toolbar interaction, JVM tests, lint and both debug APK builds passed on `5e3b725`. Drag-handle visuals were not checked on physical hardware.

### UI follow-up #6: dedicated Settings

The page menu now opens a separate Settings page with grouped search/start, appearance, site and privacy controls. Switches expose their state; option rows show the current value and offer explicit radio choices. Existing preference keys/defaults stay intact, including per-host controls, and clearing site data still requires a separate confirmation. Android 14 [CI run 50889655453](https://github.com/Stepwise-Studio/parallax-browser/actions/runs/50889655453) checked settings choices retained after activity recreation, the existing host-specific keys, safe Clear data cancellation and return to the same browser page. The selection color regression, JVM, lint and both debug APK builds passed on `951a05b`. The test did not invoke Android’s default-browser chooser or confirm destructive clearing.

### UI follow-up #7: keyboard-first new-tab search

The plus opens a focused Parallax search drawer with a right-side open/closed eye for normal/private search, plus a separate blank-tab action. [Arc’s keyboard-first launch](https://arc.net/blog/arc-search) and [Android search-plus control](https://resources.arc.net/hc/en-us/articles/27306904379031-Arc-Search-for-Android-Release-Notes) informed the interaction only. Drafts are not saved and this drawer never invokes suggestions. Private mode protects the drawer window and hands an explicitly submitted, validated URL to the isolated private activity; the exit action is visible next to Tabs. Android 14 [CI run 50893981387](https://github.com/Stepwise-Studio/parallax-browser/actions/runs/50893981387) verified focus, software keyboard and Back, discarding a draft, normal IME submission, the foreground private activity, return to the original normal tab without a corresponding normal history entry, and the blank-tab/icon controls. JVM, lint and both debug APKs passed on `cfc3353`.

### UI follow-up #8: dedicated browsing history

History now opens in its own screen, groups by device-local date, searches stored titles and addresses on-device, and reopens visits. Row removal and confirmed Clear only touch history, so an identical URL in bookmarks or favourites remains. Database schema is unchanged; the private profile never supplies normal History. Android 14 [CI run 50899108761](https://github.com/Stepwise-Studio/parallax-browser/actions/runs/50899108761) verified date sections, search and no-result state, reopening, row deletion, Clear cancellation and confirmation with synthetic visits, and retention of a same-URL bookmark. It also verified Settings persistence and the private-history boundary. Local-midnight, filter and tie-order unit tests, lint and both debug APKs passed on `dc48625`.

### UI follow-up #9: Android Autofill and password settings

The Passwords and autofill group reports Android Autofill status, refreshes it on return from Settings, and opens only the system Settings activity when the user asks. The selected provider owns any password viewing, editing, storage and authentication. Parallax adds no vault, saved-password access, provider registration or setting changes. Android 14 [CI run 50903552578](https://github.com/Stepwise-Studio/parallax-browser/actions/runs/50903552578) on `c27c03e` passed a synthetic empty login-form eligibility check, a real system Settings launch and return to the same tab, and absence of the Settings action in an isolated private session. Status unit tests, lint and both debug APK builds passed. No account was signed in and no saved credential insertion or provider-specific viewer was tested.

### UI follow-up #10: recent-tab cards

Recent tabs now close with an upward body swipe instead of the visible X. A centered grip takes deliberate left/right reorder drags without stealing horizontal browsing on the card body. Cards expose close and available earlier/later actions to assistive technology. The overview opens focused on the active browser tab, and the existing database order stays intact. Android 14 AOSP [CI run 50913499269](https://github.com/Stepwise-Studio/parallax-browser/actions/runs/50913499269) on `887bbdc` checked ordinary browsing, left and right grip drags, stored order and active tab after Activity recreation, accessibility move/close, upward closure and the previous icon/add-tab regression. Unit tests, lint and both debug APKs passed. This was a disposable AVD, not a phone or spoken TalkBack test.

### UI follow-up #11: original artwork and integrated check

The normal home page draws an original ASCII orbital chart locally; the moon and a few stars move while the artwork is visible. Animation pauses when the art scrolls away, another browser view covers it, or the app backgrounds. With Android animation off it renders a deterministic still frame. Android 14 AOSP [CI run 50916004862](https://github.com/Stepwise-Studio/parallax-browser/actions/runs/50916004862) verified actual compact-screen pixels with motion off and on, usable search and favourites, and removal of the artwork when opening a page.

On the same app tree (`f7f3377`) all 14 targeted Android checks passed, together with unit tests, lint, and both debug APK builds. Earlier regressions covered bottom and status edges, toolbar scroll/IME, icon controls, text selection, Settings, new-tab search, private isolation, History, Android Autofill and settings, and recent tabs. This was not the complete legacy device suite: its renderer-termination probe and physical-phone behavior were not part of the final gate.
