#!/usr/bin/env python3
"""Explicit partial resume of the exact interrupted c7d44a9 QA run only.
Never installs, resets, restarts the AVD, or marks full acceptance. Requires
prior exact report with completed 20 launches and recorded timeout, same
live synthetic AVD and freshly verified installed app/test APKs. An owner
must first end any timed-out synthetic instrumentation, without clearing
app data. Uses original suite implementation and recorded actual signer
cache; independent selectors produce fresh raw reports and cannot erase
earlier failure evidence.
"""
from __future__ import annotations
import importlib.util, sys, json
from pathlib import Path
spec = importlib.util.spec_from_file_location("exact_acceptance", Path(__file__).with_name("cloud-acceptance.py"))
m = importlib.util.module_from_spec(spec)
spec.loader.exec_module(m)
p=m.parser()
selectors=tuple(m.CLASS+"#"+method for method in m.METHODS)+m.LEGACY+m.COMPARISON
p.add_argument("--prior-results", type=Path, required=True)
p.add_argument("--resume-selector", action="append", choices=selectors, required=True)
p.add_argument("--ack-fixture-instrumentation-stopped", action="store_true",
               help="Operator verified only timed-out synthetic instrumentation stopped, preserving installed data.")
a=p.parse_args()
m.need(a.execute and a.ack_fixture_instrumentation_stopped,
       "Explicit already-running synthetic resume and fixture stop acknowledgement required")
m.pure_arguments(a)
m.need(a.verified_signer_cache is not None and a.serial=="emulator-5582" and a.avd_name=="ParallaxBrowserQA34"
       and a.stage=="complete" and not(a.baseline_reference or a.only or a.full_legacy or a.comparison_legacy or a.motion_repetitions or a.allow_upgrade),
       "Only exact current live-candidate partial resume, no install/upgrade/reset/comparison inflation")
prior_path=a.prior_results
m.need(prior_path.is_file() and not prior_path.is_symlink(),"Original exact prior results required")
prior=json.loads(prior_path.read_text())
prior_sha=m.sha256(prior_path)
m.need(prior.get("candidate_commit")==a.commit and prior.get("candidate_sha256")==a.sha256 and
       prior.get("test_sha256")==a.test_sha256 and prior.get("mode")=="candidate" and prior.get("stage")=="complete" and
       prior.get("runtime",{}).get("serial")==a.serial and prior["runtime"].get("avd_name")==a.avd_name,
       "Prior report exact artifact/AVD identity mismatch")
rows={r["name"]:r for r in prior["results"]}
required=["emulator-safety-and-offline","artifact-"+m.APP,"artifact-"+m.TEST,"installed-hash-"+m.APP,
          "installed-hash-"+m.TEST,"actual-launcher-resolution"]+[f"{mode}-launch-{i:02d}" for mode in ("cold","warm") for i in range(1,11)]
m.need(all(rows.get(label,{}).get("result")=="PASS" for label in required),
       "Prior full exact install/20 startup results were not verified")
m.need(rows.get("execution-stop",{}).get("result")=="FAIL" and
       "Timed out:" in rows["execution-stop"].get("reason","") and
       "clearSiteDataStopsLiveTabsAndPreservesLibrary" in rows["execution-stop"]["reason"],
       "Only resume after the specific recorded privacy-clear timeout in original full run")
m.need(len(set(a.resume_selector)) == len(a.resume_selector), "Duplicate selectors refused")
r=m.Run(a)
m.need(not r.out.exists(),"Fresh partial-resume report directory required")
r.out.mkdir(parents=True)
try:
    r.preflight()
    cert=r.artifact(a.apk,a.sha256,m.APP)
    cert_test=r.artifact(a.test_apk,a.test_sha256,m.TEST,test=True)
    m.need(cert==cert_test,"Current exact app/test signer differs")
    for pkg,expected in [(m.APP,a.sha256),(m.TEST,a.test_sha256)]:
        paths=[x.strip().removeprefix("package:") for x in r.shell("pm","path",pkg).stdout.splitlines() if x.startswith("package:")]
        m.need(len(paths)==1 and paths[0].endswith(".apk"),"Unexpected current synthetic APK installation")
        actual=r.shell("sha256sum",paths[0],check=False).stdout.strip().split()
        if actual and m.SHA.fullmatch(actual[0]):
            observed=actual[0]
        else:
            copied=r.out/(pkg+"-resume-installed.apk")
            r.adb("pull",paths[0],copied)
            try: observed=m.sha256(copied)
            finally: copied.unlink(missing_ok=True)
        m.need(observed==expected,"Installed exact APK bytes differ; resume refused")
        r.record("resume-installed-hash-"+pkg,"PASS",sha256=observed)
    raw=r.shell("cmd","package","query-activities","--brief","--components","-a",
                "android.intent.action.MAIN","-c","android.intent.category.LAUNCHER","-p",m.APP).stdout
    component=m.parse_launcher_query(raw,r.launcher_mode)
    r.write("actual-resume-launcher-resolution.txt",raw)
    r.record("resume-actual-launcher","PASS",component=component)
    r.verify_offline()
    r.record("prior-verified-startup-and-timeout","PASS",prior_report_sha256=prior_sha,
             candidate_commit=a.commit,old_failures=[x for x in prior["results"] if x["result"]=="FAIL"],
             note="Prior failures remain failures; resume neither replaces earlier evidence nor counts duplicate starts.")
    for selector in a.resume_selector:
        # Old comparison methods remain explicitly separated. Never count
        # comparison passes as acceptance of the interrupted test.
        r.suite(selector,comparison=selector in m.COMPARISON)
    r.record("partial-resume-not-complete-acceptance","BLOCKED",
             reason="Earlier exact interrupted run plus independent resume results require PM reconciliation; original failures retained.")
except Exception as e:
    r.record("resume-execution-stop","FAIL",reason=str(e))
finally:
    try:r.logs()
    except Exception as e:r.record("resume-crash-log-collection","BLOCKED",reason=str(e))
    r.save_results()
sys.exit(1 if any(x["result"]!="PASS" for x in r.results) else 0)
