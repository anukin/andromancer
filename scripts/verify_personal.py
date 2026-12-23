"""Check signed Personal and Hub APKs locally."""
import argparse
import hashlib
import os
import re
from pathlib import Path
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile

PACKAGE = "dev.andromancer.launcher.personal"
ACTIVITY = "dev.andromancer.launcher.PersonalActivity"
TRIAL_PACKAGE = PACKAGE + ".a2ui"
HUB_PACKAGE = PACKAGE + ".hub"
ANDROID = "{http://schemas.android.com/apk/res/android}"
NAME = ANDROID + "name"
INTERNET = "android.permission.INTERNET"
LICENSE_SHA256 = "e562a2ddfaf8280537795ac5ecd34e3012b6582a147ef69ba6a6a5c08c84757d"


WIDGET = "dev.andromancer.launcher.AppointmentWidget"
WIDGET_ACTIONS = {"android.appwidget.action.APPWIDGET_UPDATE", "android.intent.action.TIME_SET",
                  "android.intent.action.TIMEZONE_CHANGED", "android.intent.action.MY_PACKAGE_REPLACED"}


def widget_resources(table):
    """Resolve optimized resource paths using this APK's own resource table."""
    refs = {}
    paths = {}
    for name in ("string/appointment_widget", "string/appointment_widget_description", "layout/appointment_inactive",
                 "layout/appointment_summary", "xml/appointment_widget"):
        pattern = r"^ +resource (0x[0-9a-f]{8}) " + re.escape(name) + r"\n((?: +\([^\n]*\).*\n?)+)"
        rows = re.findall(pattern, table, re.MULTILINE)
        if len(rows) != 1:
            raise ValueError("Expected one widget resource " + name)
        ref, payload = rows[0]
        refs[name] = "@ref/" + ref
        if name == "xml/appointment_widget":
            for line in payload.splitlines():
                item = re.fullmatch(r" +\((v31)?\) \(file\) (res/[A-Za-z0-9_/-]+\.xml) type=XML", line)
                if not item or item[1] in paths:
                    raise ValueError("Unexpected widget resource configuration")
                paths[item[1]] = item[2]
    if set(paths) != {None, "v31"} or len(set(paths.values())) != 2:
        raise ValueError("Expected both widget definitions")
    return refs, paths


def check_widget_xml(xml, refs, *, modern=True):
    root = ET.fromstring(xml)
    values = {"description": refs["string/appointment_widget_description"],
              "initialLayout": refs["layout/appointment_inactive"], "previewLayout": refs["layout/appointment_summary"],
              "minWidth": "180dp", "minHeight": "102dp", "targetCellWidth": "3", "targetCellHeight": "2",
              "updatePeriodMillis": "0", "resizeMode": "0x1", "widgetFeatures": "0x2", "widgetCategory": "0x1"}
    if not modern:
        for key in ("description", "previewLayout", "targetCellWidth", "targetCellHeight"):
            del values[key]
    expected = {ANDROID + k: v for k, v in values.items()}
    if root.tag != "appwidget-provider" or len(root) or root.attrib != expected:
        found = {k.replace(ANDROID, "android:"): v for k, v in root.attrib.items() if expected.get(k) != v}
        missing = sorted(k.replace(ANDROID, "android:") for k in expected if k not in root.attrib)
        raise ValueError("Expected a Home-only widget with a private initial view "
                         f"(<{root.tag}>, {len(root)} children, differs: {found}, missing: {missing})")


def check_widget_receiver(app, refs):
    receivers = app.findall("receiver")
    attrs = {NAME: WIDGET, ANDROID + "exported": "false", ANDROID + "label": refs["string/appointment_widget"]}
    if len(receivers) != 1 or receivers[0].attrib != attrs or len(receivers[0]) != 2:
        raise ValueError("Expected one private widget receiver")
    receiver = receivers[0]
    meta = receiver.find("meta-data")
    actions = receiver.find("intent-filter")
    provider = {NAME: "android.appwidget.provider", ANDROID + "resource": refs["xml/appointment_widget"]}
    if (meta is None or len(meta) or meta.attrib != provider or actions is None or actions.attrib
            or len(actions) != len(WIDGET_ACTIONS) or {a.get(NAME) for a in actions} != WIDGET_ACTIONS
            or any(a.tag != "action" or len(a) or set(a.attrib) != {NAME} for a in actions)):
        raise ValueError("Unexpected widget declaration")
    return receiver


def check_manifest(xml, *, a2ui=False, a2ui_personal=False, widgets=False, hub=False, refs=None):
    """Check the manifest against the selected package's component and permission policy."""
    if sum((a2ui, a2ui_personal, widgets, hub)) > 1:
        raise ValueError("Choose a single package")
    root = ET.fromstring(xml)
    if hub:
        expected_version = ("57", "0.58-hub")
    elif widgets:
        expected_version = ("57", "0.58-personal")
    else:
        expected_version = ("17", "0.18-personal")
    version = (root.get(ANDROID + "versionCode"), root.get(ANDROID + "versionName"))
    if (a2ui_personal or widgets or hub) and version != expected_version:
        raise ValueError("Unexpected APK version")
    package = variant_package(a2ui=a2ui, hub=hub)
    receiver = package + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
    if root.tag != "manifest" or root.get("package") != package or ANDROID + "sharedUserId" in root.attrib:
        raise ValueError(f"Expected isolated package {package}")
    for child in root:
        if child.tag not in {"uses-sdk", "application", "permission", "uses-permission"}:
            raise ValueError(f"Unexpected manifest element <{child.tag}>")
        if child.tag != "application" and len(child):
            raise ValueError(f"Unexpected nested elements in <{child.tag}>")
    declared = root.findall("permission")
    requested = root.findall("uses-permission")
    network_requests = [p for p in requested if p.get(NAME) == INTERNET]
    expected_network = [{NAME: INTERNET}] if hub else []
    if [p.attrib for p in network_requests] != expected_network:
        raise ValueError("Unexpected INTERNET permission declaration")
    requested = [p for p in requested if p.get(NAME) != INTERNET]
    if declared or requested:
        if (len(declared) != 1 or len(requested) != 1
                or declared[0].get(NAME) != receiver
                or requested[0].get(NAME) != receiver
                or declared[0].get(ANDROID + "protectionLevel") not in {"0x2", "signature"}):
            raise ValueError(f"Unexpected permissions: {[p.get(NAME) for p in declared + requested]}")

    apps = root.findall("application")
    if len(apps) != 1 or apps[0].get(ANDROID + "allowBackup") != "false":
        raise ValueError("Expected one application with backups disabled")
    app = apps[0]
    if (app.get(ANDROID + "fullBackupContent") != "false" or not app.get(ANDROID + "dataExtractionRules")
            or app.get(ANDROID + "usesCleartextTraffic") != "false" or NAME in app.attrib):
        raise ValueError("Expected restricted data export, no cleartext and no custom application")
    for flag in ("debuggable", "testOnly"):
        if app.get(ANDROID + flag, "false") != "false":
            raise ValueError(f"Unexpected {flag} flag")
    # AndroidX UI dependencies declare two optional window libraries.
    with_widgets = widgets or hub
    libraries = {"androidx.window.extensions", "androidx.window.sidecar"} if a2ui or a2ui_personal or with_widgets else set()
    for item in app.findall("uses-library"):
        name = item.get(NAME)
        if (name not in libraries or len(item)
                or item.attrib != {NAME: name, ANDROID + "required": "false"}):
            raise ValueError("Unexpected application library")
        libraries.remove(name)
    if with_widgets and not refs:
        raise ValueError("Missing widget resource table")
    widget = check_widget_receiver(app, refs) if with_widgets else None
    components = [child for child in app if child.tag != "uses-library" and child is not widget]
    if (len(components) != 1 or components[0].tag != "activity" or components[0].get(NAME) != ACTIVITY
            or components[0].get(ANDROID + "exported") != "true"):
        raise ValueError(f"Expected only one exported activity, {ACTIVITY}, and no unexpected components")
    activity = components[0]
    if len(activity) != 1 or activity[0].tag != "intent-filter":
        raise ValueError("Expected exactly one activity intent filter")
    expected = {"action": "android.intent.action.MAIN", "category": "android.intent.category.LAUNCHER"}
    entries = activity[0]
    if (len(entries) != 2 or {item.tag: item.get(NAME) for item in entries} != expected
            or any(len(item) for item in entries)):
        raise ValueError("Only a MAIN/LAUNCHER intent filter is allowed")


def variant_package(*, a2ui, hub):
    if hub:
        return HUB_PACKAGE
    return TRIAL_PACKAGE if a2ui else PACKAGE


def check_archive(apk, *, a2ui=False, widgets=False, hub=False):
    widgets = widgets or hub
    a2ui = a2ui or widgets
    with zipfile.ZipFile(apk) as archive:
        if len(set(archive.namelist())) != len(archive.infolist()):
            raise ValueError("Duplicate APK entries")
        if any(path.lower().endswith(".gguf") for path in archive.namelist()):
            raise ValueError("Unexpected bundled model")
        allowed = {"lib/arm64-v8a/libandromancer.so", "lib/arm64-v8a/libandroidx.graphics.path.so"}
        if any(path.startswith("lib/") and path not in allowed for path in archive.namelist()):
            raise ValueError("Unexpected native library")
        # Non-minified trial builds retain these class descriptors in the DEX string table.
        dex = [archive.read(path) for path in archive.namelist() if path.endswith(".dex")]
        widget_classes = ("AppointmentWidget", "HomeWidgets", "WidgetAlarmKt", "WidgetRefreshPlan")
        for name in ("PersonalActivity", "LocalInference", "AppCatalog", "MainActivity", "ScheduleReceiver",
                     "AppSurface", "HuggingFaceTransport", "HubDownloads", *widget_classes):
            descriptor = f"Ldev/andromancer/launcher/{name};".encode()
            required = name in {"PersonalActivity", "LocalInference"} or (name == "AppSurface" and a2ui)
            if name in widget_classes:
                required = widgets
            if name in {"HuggingFaceTransport", "HubDownloads"}:
                required = hub
            if any(descriptor in data for data in dex) != required:
                raise ValueError(f"Unexpected class set for personal APK: {name}")
        if any(b"Lokhttp3/OkHttpClient;" in data for data in dex) != hub:
            raise ValueError("Unexpected OkHttpClient dependency set")
        # MacModelKt is also the name of the release stub. Only debug contains this endpoint.
        if any(b"http://127.0.0.1:18081/v1/chat/completions" in data for data in dex):
            raise ValueError("Unexpected debug Mac endpoint")
        if any(b"Landroidx/a2ui/" in data for data in dex) != a2ui:
            raise ValueError("Unexpected AndroidX A2UI dependency set")
        native = archive.read("lib/arm64-v8a/libandromancer.so")
        header = native[:20]
        # ELF64, little-endian, shared object (3), EM_AARCH64 (183).
        if header[:6] != b"\x7fELF\x02\x01" or header[16:20] != b"\x03\x00\xb7\x00":
            raise ValueError("Expected an ARM64 inference library")
        checkout = os.fsencode(Path(__file__).resolve().parents[1]) + b"/"
        if re.search(rb"/(?:Users|home)/[^/\0]+/", native) or checkout in native:
            raise ValueError("Local build path in inference library. Rebuild with scripts/build-inference.sh.")
        # Catch a dependency that took its version from the enclosing Andromancer checkout.
        if b"\x004762ad7\x00" not in native or b"\x000.0.6000\x00" not in native:
            raise ValueError("Unexpected llama.cpp build version. Rebuild with scripts/build-inference.sh.")
        if hashlib.sha256(archive.read("assets/llama-license.txt")).hexdigest() != LICENSE_SHA256:
            raise ValueError("Unexpected llama.cpp b6000 license")


def verify(apk, *, a2ui=False, a2ui_personal=False, widgets=False, hub=False):
    sdk = Path(os.getenv("ANDROID_HOME", Path.home() / "Library/Android/sdk"))
    tools = sdk / "cmdline-tools/22.0"
    if not tools.is_dir():
        tools = sdk / "cmdline-tools/latest"
    env = os.environ.copy()
    env.setdefault("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home")

    def run(*args):
        return subprocess.run(args, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                              text=True, check=True, timeout=10, env=env).stdout

    run(sdk / "build-tools/36.0.0/apksigner", "verify", apk)
    analyzer = tools / "bin/apkanalyzer"
    refs = None
    if widgets or hub:
        refs, paths = widget_resources(run(sdk / "build-tools/36.0.0/aapt2", "dump", "resources", apk))
        for config, path in paths.items():
            check_widget_xml(run(analyzer, "resources", "xml", "--file", path, apk), refs, modern=config == "v31")
    check_manifest(run(analyzer, "manifest", "print", apk),
                   a2ui=a2ui, a2ui_personal=a2ui_personal, widgets=widgets, hub=hub, refs=refs)
    check_archive(apk, a2ui=a2ui or a2ui_personal, widgets=widgets, hub=hub)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--widgets", action="store_true", help="Expect Personal with the opt-in appointment widget")
    mode.add_argument("--hub", action="store_true", help="Expect the separate Hub APK with model downloads")
    mode.add_argument("--a2ui-personal", action="store_true", help="Expect the interactive Personal upgrade")
    mode.add_argument("--a2ui", action="store_true", help="Expect the separate interactive A2UI APK")
    args = parser.parse_args()
    try:
        verify(args.apk.resolve(), a2ui=args.a2ui, a2ui_personal=args.a2ui_personal, widgets=args.widgets, hub=args.hub)
    except (OSError, subprocess.SubprocessError, ET.ParseError, ValueError, KeyError, zipfile.BadZipFile) as error:
        sys.exit(f"Personal APK verification failed: {error}")
    package = variant_package(a2ui=args.a2ui, hub=args.hub)
    print(f"Verified {package} signature, manifest restrictions, ARM64 library and license")
