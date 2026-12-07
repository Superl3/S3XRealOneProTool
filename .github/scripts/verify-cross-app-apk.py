#!/usr/bin/env python3
"""Source boundary and actual APK identity/signature checks; no hardware claims."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
A = "{http://schemas.android.com/apk/res/android}"
EYE = "io.github.xrealeyetools"
BRIDGE = "io.github.superl3.puckbridge"
STATUS = BRIDGE + ".STATUS_PERMISSION"
VPN = "android.net.VpnService"
APPS = {"eye": ("xreal-hand-mouse", EYE, 34), "bridge": ("puck-wireless-bridge", BRIDGE, 29)}

def require(ok, message):
    if not ok:
        raise RuntimeError(message)

def names(nodes):
    return {n.get(A+"name") for n in nodes}

def actions(node):
    return names(node.findall(".//intent-filter/action"))

def source_boundary():
    eye, bridge = [ET.parse(ROOT/p/"app/src/main/AndroidManifest.xml").getroot()
                   for p,_,_ in APPS.values()]
    for p,pkg,_ in APPS.values():
        gradle = ROOT/p/"app"
        build = gradle/("build.gradle.kts" if (gradle/"build.gradle.kts").exists() else "build.gradle")
        require(re.findall(r'\bapplicationId\s*(?:=\s*)?["\x27]([^"\x27]+)["\x27]',build.read_text())==[pkg],
                "Unexpected source applicationId")
    for m in (eye,bridge):
        require(not m.get(A+"sharedUserId"),"Shared UID not allowed")
        require(m.find("application").get(A+"allowBackup")=="false","Backup boundary changed")
    ea,ba=eye.find("application"),bridge.find("application")
    ep,bp=names(eye.findall("uses-permission")),names(bridge.findall("uses-permission"))
    require(STATUS not in ep and STATUS in bp,"Bridge private status permission crossed boundary")
    require(names(eye.findall("permission")).isdisjoint(names(bridge.findall("permission"))),"Permission collision")
    status=[n for n in bridge.findall("permission") if n.get(A+"name")==STATUS]
    require(len(status)==1 and status[0].get(A+"protectionLevel")=="signature","Status permission changed")
    def authorities(app,pkg):
        return {s.replace("$"+"{applicationId}",pkg) for p in app.findall("provider")
                for s in p.get(A+"authorities","").split(";") if s}
    require(authorities(ea,EYE).isdisjoint(authorities(ba,BRIDGE)),"Provider authority collision")
    require(VPN not in actions(ea),"Eye Tools must not own VPN")
    require("android.hardware.usb.action.USB_DEVICE_ATTACHED" not in actions(ba),"Bridge claimed USB attach")
    require("android.permission.SYSTEM_ALERT_WINDOW" not in bp and
            "moe.shizuku.manager.permission.API_V23" not in bp,"Bridge acquired Eye privileges")
    services={n.get(A+"name"):n for n in ba.findall("service")}
    host,vpn=services.get(".BridgeService"),services.get(".PuckVpnService")
    require(host is not None and host.get(A+"exported")=="false" and
            host.get(A+"foregroundServiceType")=="connectedDevice","Host service boundary changed")
    require(vpn is not None and vpn.get(A+"permission")=="android.permission.BIND_VPN_SERVICE" and
            vpn.get(A+"exported")=="true" and vpn.get(A+"process")==":vpn" and
            VPN in actions(vpn),"VPN permission or process boundary changed")
    require(all(s is vpn or s.get(A+"exported")=="false" for s in services.values()),"Exported Bridge service")
    for app in (ea,ba):
        launcher=[n for n in app.findall("activity") if "android.intent.action.MAIN" in actions(n)
                  and "android.intent.category.LAUNCHER" in names(n.findall(".//intent-filter/category"))]
        require(len(launcher)==1 and launcher[0].get(A+"exported")=="true","Launcher identity changed")
    return {"eye_package":EYE,"bridge_package":BRIDGE,"shared_uid":False,"provider_collision":False,
            "bridge_status_permission":"signature","vpn_process":":vpn","scope":"source manifests"}

def compact_ui_contract():
    # Static checks only: preserve action IDs, explicit hidden disclosures and accessible info.
    layout=ET.parse(ROOT/"xreal-hand-mouse/app/src/main/res/layout/activity_main.xml").getroot()
    views={}
    for node in layout.iter():
        name=node.get(A+"id","")
        if name.startswith("@+id/"):
            key=name.split("/")[-1]
            require(key not in views,"Duplicate home view ID: "+key)
            views[key]=node
    required={"btnNativeRemote","btnNativeFov","btnOpenHardware","btnOpenShizuku","btnRecord","btnOpenLastRecording",
              "btnEnhanceRecordings","btnStartCapture","btnStopCapture","btnGrantPermissions",
              "btnOpenAccessibilitySettings","btnToggleUsage","btnTogglePreview","btnToggleSetup",
              "btnToggleLog","btnMoreTools","voiceLangGroup","voiceLangKo","voiceLangEn",
              "previewImage","handOverlay","logText","btnBatteryAppSettings",
              "btnBatteryBackgroundUsage","btnBatteryDeviceSettings"}
    require(required.issubset(views),"Missing compact home action: "+str(required-views.keys()))
    for key in ("usageCard","previewCard","moreTools","logCard","accessibilitySteps","dexDisplayStatusText"):
        require(views[key].get(A+"visibility")=="gone","Default disclosure not collapsed: "+key)
    for key in ("btnInfoDex","btnInfoRecorder","btnInfoSetup","btnInfoAccess","btnInfoBattery"):
        require(views[key].tag=="ImageButton" and bool(views[key].get(A+"contentDescription")),
                "Info action not accessible: "+key)
    pref=ET.parse(ROOT/"xreal-hand-mouse/app/src/main/res/xml/preferences.xml").getroot()
    cat="com.raphael.handmouse.ExpandableSettingsCategory"
    categories=[n for n in pref if n.tag==cat]
    require(len(categories)==8 and len({n.get(A+"key") for n in categories})==8,"Settings sections contract")
    require(pref[0].tag=="com.raphael.handmouse.ShizukuSetupPreference","Shizuku must be first visible setting")
    require(any(n.tag==cat and n.get(A+"key")=="hm_advanced" for n in pref.iter()),"Advanced disclosure missing")
    bridge=(ROOT/"puck-wireless-bridge/app/src/main/java/io/github/superl3/puckbridge/MainActivity.java").read_text()
    render=bridge.split("private void render(){",1)[1].split("private ImageButton iconButton",1)[0]
    require("showWifiInfo" in render and "this::overview" in render and "BridgeService.config" not in render,
            "Bridge explicit credential/info disclosure changed")
    return {"home_view_ids":len(views),"required_actions":len(required),"info_actions":5,
            "default_disclosures":"collapsed","settings_categories":len(categories),"shizuku_setup":True,"scope":"static UI contract; no rendered/device proof"}

def command(*args):
    return subprocess.check_output([str(a) for a in args],text=True,stderr=subprocess.STDOUT)

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("--app",choices=APPS,required=True)
    parser.add_argument("--apk",type=Path,required=True)
    parser.add_argument("--output",type=Path,required=True)
    args=parser.parse_args()
    boundary=source_boundary()
    ui=compact_ui_contract()
    project,package,minimum=APPS[args.app]
    tools=Path(os.environ.get("ANDROID_SDK_ROOT") or os.environ["ANDROID_HOME"])/"build-tools/35.0.0"
    apk=args.apk.resolve()
    require(apk.is_file(),"APK missing")
    badging=command(tools/"aapt2","dump","badging",apk)
    actual=re.search(r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']*)'",badging,re.M)
    require(actual is not None and actual.group(1)==package,"APK package mismatch")
    compiled=command(tools/"aapt2","dump","xmltree","--file","AndroidManifest.xml",apk)
    def sdk_value(name):
        pattern=r"\b"+name+r"(?:\(0x[0-9a-fA-F]+\))?\s*=\s*(?:\(type 0x[0-9a-fA-F]+\)\s*)?(0[xX][0-9a-fA-F]+|[0-9]+)(?=\s|$)"
        match=re.search(pattern,compiled)
        if not match:
            raise RuntimeError("Compiled SDK attribute missing: "+name+"; "+repr(
                [line for line in compiled.splitlines() if name in line]))
        raw=match.group(1)
        return int(raw,16 if raw.lower().startswith("0x") else 10)
    actual_min,actual_target=sdk_value("minSdkVersion"),sdk_value("targetSdkVersion")
    require(actual_min==minimum,"APK minSdk mismatch: "+str(actual_min))
    require(actual_target==35,"APK targetSdk mismatch: "+str(actual_target))
    signer=command(tools/"apksigner","verify","--print-certs",apk)
    certs=re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)$",signer,re.M)
    require(certs and all(len(v)==64 for v in certs),"Missing certificate hash")
    require(package in compiled,"Compiled manifest identity missing")
    reports=sorted((ROOT/project/"app/build/test-results/testDebugUnitTest").glob("TEST-*.xml"))
    totals=dict(tests=0,failures=0,errors=0,skipped=0)
    for path in reports:
        suite=ET.parse(path).getroot()
        for k in totals:
            totals[k]+=int(suite.get(k,"0"))
    require(reports and totals["tests"]>0 and totals["failures"]==0 and totals["errors"]==0,
            "Missing/failing unit-test reports")
    evidence={"revision":command("git","-C",ROOT,"rev-parse","HEAD").strip(),
              "app":args.app,"application_id":package,"version_code":actual.group(2),"version_name":actual.group(3),
              "min_sdk":minimum,"target_sdk":35,"apk_sha256":hashlib.sha256(apk.read_bytes()).hexdigest(),
              "certificate_sha256":certs,"tests":totals,"source_boundary":boundary,"compact_ui":ui,
              "installed_signature_compatibility":"NOT_TESTED","physical_coexistence":"NOT_TESTED"}
    args.output.mkdir(parents=True,exist_ok=True)
    (args.output/"cross-app-boundary.json").write_text(json.dumps(evidence,indent=2)+"\n")
    (args.output/"compiled-manifest.txt").write_text(compiled)
    print("CROSS_APP_BOUNDARY",json.dumps(evidence,sort_keys=True))

if __name__=="__main__":
    main()
