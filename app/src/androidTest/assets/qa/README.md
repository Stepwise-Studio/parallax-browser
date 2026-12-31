# Synthetic acceptance fixtures

Only reserved .test HTTPS origins are routed to these bundled assets by the instrumentation test WebViewClient. The production client runs first for filtering and receives the original lifecycle/history/SSL/error/renderer callbacks; all other requests are intercepted with synthetic failures. No real site or credential is used. Run only in an independently verified disconnected disposable cloud emulator.

- /page/short, /page/long, /page/fixed, /page/growth?theme=light|dark|mixed: reachable link, dynamic height, physical-touch and chrome-bound checks.
- /page/form, /page/storage: synthetic text, permission deny, localStorage/cookie marker.
- /page/spa, /page/redirect, /page/destination: same-document pushState and explicitly **client-side** redirects.
- /page/subresource, /missing-image: intentionally failed subresource (404), keep main page usable.
- /page/error: intentionally failed main-frame (503).

WebResourceResponse cannot manufacture HTTP 3xx redirects, TLS errors or real DNS failures. These fixtures must not be described as testing genuine TLS, network or HTTP redirection transport. Private process is inspected via UI and package-local profile/process/window state only; same-origin private DOM storage requires a separate controlled test server or process-scoped harness. No private screenshots.


## Test evidence / release gates

Run `python3 scripts/cloud-acceptance.py --self-test` for the purely local runner/parser/fixture checks. Default invocation is dry-run and calls no SDK or ADB. Actual execution requires exact app/test APK hashes, full build-source commit, exact AVD name/serial, explicit disposable approval and pre-existing offline state. No emulator start, erase, uninstall, setting change, SDK download, build or network access is done on your behalf. Deliberate failure to prove disconnection or identity stops before installation. A previous install requires explicit `--allow-upgrade` and matching signers; clean dedicated instances are preferred.

The new suite performs:
1. Actual pointer hit-testing of the final link in short, long, fixed-footer, dynamically grown documents; compact browser restore and reverse scroll. Asset DOM confirms trusted tap, not injected JavaScript click.
2. Failed subresource, client-side redirect, same-document SPA history/back, 503 failure and native Retry; unsuccessful visit excluded from history.
3. Physical web input and address focus, native IME, rotation while editing, cancel without navigation.
4. Native permission denial and stale same-origin approval.
5. Private process and profile separation, FLAG_SECURE state, private termination and cleanup, fresh profile on re-entry, retained normal storage/history exclusion. No private screenshot or private DOM extraction.
6. Actual Room history clear/undo/revisit generation fence and same-URL bookmark retention.
7. Native control hit bounds and repeated scroll/address edit/menu/overview workload, explicit screenshot metadata, app-window framestats, live memory/process snapshots.

Staged execution: start with `--stage startup` (verified install, exact installed bytes, 10 cold + 10 warm launches), then `--stage p0` (also last-link/chrome, navigation/error/retry and private process/reset). Use `--stage complete --full-legacy --comparison-legacy` for full candidate and separately labelled comparisons, on the same approved disposable test profile. All partial stages remain BLOCKED for release. If preserving an existing synthetic install, `--allow-upgrade` first verifies the original signer; fresh install after an upgrade requires the operator to explicitly reset **only the approved synthetic browser package** on its dedicated AVD after preserving evidence. This runner never performs that reset.

For baseline comparison, use an old independently built app/test pair and `--baseline-reference` on its own dedicated clean test image. Run the candidate with `--comparison-legacy` on the same display/API/environment profile for the same two legacy scroll methods and repeated startup timings. Candidate comparison-only mode uses the original 520/420/650/0 scroll positions and original typing/paging action sequence; normal acceptance adds the new restore-control action. The comparison does not replace full chrome coverage. The old suite may not have in-process frame evidence; unavailable data explicitly stays BLOCKED. `--full-legacy` runs the intentionally refit existing test classes and records actual skip/failure (including sensor grant/system prerequisites); offline filter checks now use known built-in seed and deterministic parser rules rather than downloading EasyList; neither baseline mode nor a subset counts as full acceptance. See the PM release matrix for additional device profiles, actual renderer termination, tab eviction, external intent, fill/selection, transport/TLS, image review, permissions, storage cleanup and hardware gates.
