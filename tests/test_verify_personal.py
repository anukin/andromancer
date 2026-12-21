import hashlib
import io
import subprocess
import unittest
from unittest.mock import patch
import zipfile

from scripts.verify_personal import check_archive, check_manifest, check_widget_xml, verify, widget_resources


MANIFEST = """<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="dev.andromancer.launcher.personal">
  <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="35" />
  <application android:allowBackup="false" android:fullBackupContent="false"
      android:usesCleartextTraffic="false" android:dataExtractionRules="@xml/personal_data">
    <activity android:name="dev.andromancer.launcher.PersonalActivity" android:exported="true">
      <intent-filter>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
      </intent-filter>
    </activity>
  </application>
</manifest>"""

ANDROIDX = """
  <permission android:name="dev.andromancer.launcher.personal.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
      android:protectionLevel="0x2" />
  <uses-permission android:name="dev.andromancer.launcher.personal.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" />
"""
INTERNET_PERMISSION = '<uses-permission android:name="android.permission.INTERNET"/>'


TABLE = """    resource 0x7f080010 string/appointment_widget
      () "Appointments"
    resource 0x7f080011 string/appointment_widget_description
      () "Description"
    resource 0x7f070020 layout/appointment_summary
      () (file) res/AB.xml type=XML
    resource 0x7f070021 layout/appointment_inactive
      () (file) res/BC.xml type=XML
    resource 0x7f0b0022 xml/appointment_widget
      () (file) res/CD.xml type=XML
      (v31) (file) res/EF.xml type=XML
"""
WIDGET_XML = """<appwidget-provider xmlns:android="http://schemas.android.com/apk/res/android"
    android:description="@ref/0x7f080011" android:minWidth="180dp" android:minHeight="102dp"
    android:updatePeriodMillis="0" android:initialLayout="@ref/0x7f070021"
    android:resizeMode="0x1" android:widgetCategory="0x1" android:widgetFeatures="0x2"
    android:previewLayout="@ref/0x7f070020" android:targetCellWidth="3" android:targetCellHeight="2" />"""
RECEIVER = """<receiver android:label="@ref/0x7f080010" android:name="dev.andromancer.launcher.AppointmentWidget"
    android:exported="false">
    <intent-filter>
      <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
      <action android:name="android.intent.action.TIME_SET" />
      <action android:name="android.intent.action.TIMEZONE_CHANGED" />
      <action android:name="android.intent.action.MY_PACKAGE_REPLACED" />
    </intent-filter>
    <meta-data android:name="android.appwidget.provider" android:resource="@ref/0x7f0b0022" />
</receiver>"""


class PersonalManifest(unittest.TestCase):
    def test_only_the_home_widget_and_the_matching_private_receiver(self):
        refs, paths = widget_resources(TABLE)
        self.assertEqual(paths, {None: "res/CD.xml", "v31": "res/EF.xml"})
        legacy = (WIDGET_XML.replace('android:description="@ref/0x7f080011"', "")
                  .replace('android:previewLayout="@ref/0x7f070020"', "")
                  .replace('android:targetCellWidth="3" android:targetCellHeight="2"', ""))
        check_widget_xml(legacy, refs, modern=False)
        with self.assertRaises(ValueError):
            check_widget_xml(WIDGET_XML, refs, modern=False)
        with self.assertRaises(ValueError):
            check_widget_xml(legacy, refs)
        check_widget_xml(WIDGET_XML, refs)
        version = 'android:versionCode="57" android:versionName="0.58-personal"'
        valid = (MANIFEST.replace("<manifest ", "<manifest " + version + " ")
                 .replace("</manifest>", ANDROIDX + "</manifest>")
                 .replace("</application>", RECEIVER + "</application>"))
        check_manifest(valid, widgets=True, refs=refs)
        for invalid in (
            valid.replace("0.58", "0.57"), valid.replace("AppointmentWidget", "ScheduleReceiver"),
            valid.replace('exported="false"', 'exported="true"'), valid.replace("TIME_SET", "BOOT_COMPLETED"),
            valid.replace("MY_PACKAGE_REPLACED", "TIME_SET"), valid.replace("@ref/0x7f0b0022", "@ref/0x7f0b0023"),
            valid.replace(RECEIVER, ""), valid.replace(RECEIVER, RECEIVER * 2),
            valid.replace("</receiver>", "<receiver/></receiver>"),
            valid.replace("</application>", "<service/></application>"),
            valid.replace("</manifest>", INTERNET_PERMISSION + "</manifest>"),
        ):
            with self.subTest(xml=invalid), self.assertRaises(ValueError):
                check_manifest(invalid, widgets=True, refs=refs)
        for mode in ({}, {"a2ui_personal": True}, {"widgets": True}, {"a2ui": True, "widgets": True}):
            with self.subTest(mode=mode), self.assertRaises(ValueError):
                check_manifest(valid, **mode)
        for invalid in (TABLE * 2, TABLE.replace("res/CD", "res/../CD"), TABLE.replace("inactive", "other"),
                        TABLE.replace("v31", "v29"), TABLE.replace("res/CD", "res/EF"), TABLE.replace("v31", "")):
            with self.assertRaises(ValueError):
                widget_resources(invalid)
        for invalid in (
            WIDGET_XML.replace('widgetCategory="0x1"', 'widgetCategory="0x3"'),
            WIDGET_XML.replace('widgetFeatures="0x2"', 'widgetFeatures="0x0"'),
            WIDGET_XML.replace("7f070021", "7f070020"),
            WIDGET_XML.replace("/>", 'android:configure="dev.example.Other" />'),
            WIDGET_XML.replace('updatePeriodMillis="0"', 'updatePeriodMillis="1800000"'),
            WIDGET_XML.replace("102dp", "156dp"),
            WIDGET_XML.replace('targetCellHeight="2"', 'targetCellHeight="3"'),
        ):
            with self.subTest(xml=invalid), self.assertRaises(ValueError):
                check_widget_xml(invalid, refs)

    def test_hub_requires_one_internet_permission_with_or_without_androidx(self):
        refs, _ = widget_resources(TABLE)
        version = 'android:versionCode="57" android:versionName="0.58-hub"'
        hub = (MANIFEST.replace("launcher.personal", "launcher.personal.hub")
               .replace("<manifest ", "<manifest " + version + " ")
               .replace("</application>", RECEIVER + "</application>"))
        for pair in ("", ANDROIDX.replace("personal.DYNAMIC", "personal.hub.DYNAMIC")):
            with self.subTest(androidx=bool(pair)):
                valid = hub.replace("</manifest>", pair + INTERNET_PERMISSION + "</manifest>")
                check_manifest(valid, hub=True, refs=refs)
                for permission in ("", INTERNET_PERMISSION * 2,
                                   INTERNET_PERMISSION + INTERNET_PERMISSION.replace("INTERNET", "ACCESS_NETWORK_STATE"),
                                   INTERNET_PERMISSION.replace("/>", ' android:maxSdkVersion="28"/>'),
                                   INTERNET_PERMISSION.replace("uses-permission", "uses-permission-sdk-23")):
                    with self.subTest(permission=permission), self.assertRaises(ValueError):
                        check_manifest(valid.replace(INTERNET_PERMISSION, permission), hub=True, refs=refs)
                for invalid in (valid.replace("0.58-hub", "0.58-personal"), valid.replace('versionCode="57"', 'versionCode="56"'),
                                valid.replace("launcher.personal.hub", "launcher.personal"), valid.replace(RECEIVER, ""),
                                valid.replace('usesCleartextTraffic="false"', 'usesCleartextTraffic="true"'),
                                valid.replace('allowBackup="false"', 'allowBackup="true"')):
                    with self.subTest(xml=invalid), self.assertRaises(ValueError):
                        check_manifest(invalid, hub=True, refs=refs)
                for mode in ({}, {"widgets": True}, {"a2ui": True}, {"hub": True, "widgets": True}):
                    with self.subTest(mode=mode), self.assertRaises(ValueError):
                        check_manifest(valid, refs=refs, **mode)

        invalid_pair = hub.replace("</manifest>", INTERNET_PERMISSION + ANDROIDX + "</manifest>")
        with self.assertRaisesRegex(ValueError, "Unexpected permissions"):
            check_manifest(invalid_pair, hub=True, refs=refs)

    def test_personal_upgrade_keeps_the_package_and_is_checked_separately(self):
        version = 'android:versionCode="17" android:versionName="0.18-personal"'
        optional = '<uses-library android:name="androidx.window.sidecar" android:required="false"/>'
        upgrade = (MANIFEST.replace("<manifest ", "<manifest " + version + " ")
                   .replace("</manifest>", ANDROIDX + "</manifest>")
                   .replace("</application>", optional + "</application>"))
        check_manifest(upgrade, a2ui_personal=True)
        for invalid in (
            MANIFEST, upgrade.replace("17", "12"), upgrade.replace("0.18", "0.13"),
            upgrade.replace("launcher.personal", "launcher.personal.a2ui"),
            upgrade.replace("personal.DYNAMIC", "other.DYNAMIC"),
            upgrade.replace('required="false"', 'required="true"'), upgrade.replace("MAIN", "VIEW"),
            upgrade.replace("LAUNCHER", "HOME"), upgrade.replace("sidecar", "unrelated"),
            upgrade.replace("</application>", "<provider/></application>"),
            upgrade.replace("</manifest>", '<uses-permission android:name="android.permission.INTERNET"/></manifest>'),
        ):
            with self.subTest(xml=invalid), self.assertRaises(ValueError):
                check_manifest(invalid, a2ui_personal=True)
        for mode in ({}, {"a2ui": True}, {"a2ui": True, "a2ui_personal": True}):
            with self.subTest(mode=mode), self.assertRaises(ValueError):
                check_manifest(upgrade, **mode)

    def test_a2ui_has_its_own_package_and_strict_optional_libraries(self):
        optional = ('<uses-library android:name="androidx.window.extensions" android:required="false"/>'
                    '<uses-library android:name="androidx.window.sidecar" android:required="false"/>')
        base = MANIFEST.replace("</manifest>", ANDROIDX + "</manifest>")
        trial = base.replace("launcher.personal", "launcher.personal.a2ui").replace(
            "</application>", optional + "</application>")
        check_manifest(trial, a2ui=True)
        for invalid in (
            base, trial.replace("a2ui.DYNAMIC", "DYNAMIC"),
            trial.replace("sidecar", "extensions"), trial.replace("sidecar", "other"),
            trial.replace('required="false"', 'required="true"'),
            trial.replace('required="false"/>', 'required="false"><receiver/></uses-library>'),
            trial.replace("</application>", "<service/></application>"),
            trial.replace("LAUNCHER", "HOME"),
            trial.replace("</manifest>", '<uses-permission android:name="android.permission.INTERNET"/></manifest>'),
        ):
            with self.subTest(xml=invalid), self.assertRaises(ValueError):
                check_manifest(invalid, a2ui=True)
        for invalid in (trial, base.replace("</application>", optional + "</application>")):
            with self.assertRaises(ValueError):
                check_manifest(invalid)

    def test_only_private_signature_permission_is_optional(self):
        check_manifest(MANIFEST)
        allowed = MANIFEST.replace("</manifest>", ANDROIDX + "</manifest>")
        check_manifest(allowed)
        for invalid in (
            allowed.replace("0x2", "0x0"),
            allowed.replace("personal.DYNAMIC", "another.DYNAMIC"),
            allowed.replace("</manifest>", '<uses-permission android:name="android.permission.INTERNET"/></manifest>'),
            MANIFEST.replace("</manifest>", '<uses-permission-sdk-23 android:name="android.permission.SEND_SMS"/></manifest>'),
        ):
            with self.subTest(xml=invalid), self.assertRaises(ValueError):
                check_manifest(invalid)

    def test_rejects_wrong_identity_debug_backup_and_home_intents(self):
        for original, replacement in (
            ("launcher.personal", "launcher"),
            ("PersonalActivity", "MainActivity"),
            ('allowBackup="false"', 'allowBackup="true"'),
            ('android:allowBackup="false"', ""),
            ("<application", '<application android:debuggable="true"'),
            ("<application", '<application android:testOnly="true"'),
            ('fullBackupContent="false"', 'fullBackupContent="true"'),
            ('android:dataExtractionRules="@xml/personal_data"', ""),
            ('usesCleartextTraffic="false"', 'usesCleartextTraffic="true"'),
            ("LAUNCHER", "HOME"),
            ("</intent-filter>", '<category android:name="android.intent.category.HOME"/></intent-filter>'),
            ("</activity>", "<intent-filter/></activity>"),
            ("</manifest>", "<queries/></manifest>"),
            ("</manifest>", "<instrumentation/></manifest>"),
        ):
            with self.subTest(replacement=replacement), self.assertRaises(ValueError):
                check_manifest(MANIFEST.replace(original, replacement))

    def test_rejects_other_components_even_if_unexported(self):
        for tag in ("receiver", "provider", "service", "activity-alias", "activity"):
            item = f'<{tag} android:name=".Extra" android:exported="false"/>'
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                check_manifest(MANIFEST.replace("</application>", item + "</application>"))


class PersonalArchive(unittest.TestCase):
    def test_native_architecture_and_license(self):
        header = b"\x7fELF\x02\x01" + bytes(10) + b"\x03\x00\xb7\x00"
        header += b"\x004762ad7\x000.0.6000\x00"
        license_text = b"fixture"

        def apk(library, license_data, extra=None):
            data = io.BytesIO()
            with zipfile.ZipFile(data, "w") as archive:
                archive.writestr("classes.dex", b"Ldev/andromancer/launcher/PersonalActivity;\0"
                                 b"Ldev/andromancer/launcher/LocalInference;\0")
                if extra:
                    archive.writestr(*extra)
                archive.writestr("lib/arm64-v8a/libandromancer.so", library)
                archive.writestr("assets/llama-license.txt", license_data)
            return data

        with patch("scripts.verify_personal.LICENSE_SHA256", hashlib.sha256(license_text).hexdigest()):
            check_archive(apk(header, license_text))
            with self.assertRaisesRegex(ValueError, "model"):
                check_archive(apk(header, license_text, ("assets/unexpected.GGUF", b"GGUF")))
            surface = b"Ldev/andromancer/launcher/AppSurface;"
            runtime = b"Landroidx/a2ui/compose/runtime/A2uiMessageParser;"
            check_archive(apk(header, license_text, ("classes2.dex", surface + runtime)), a2ui=True)
            widget = b"Ldev/andromancer/launcher/AppointmentWidget;"
            with self.assertRaisesRegex(ValueError, "AppointmentWidget"):
                check_archive(apk(header, license_text, ("classes2.dex", surface + runtime + widget)), a2ui=True)
            with self.assertRaisesRegex(ValueError, "AppSurface"):
                check_archive(apk(header, license_text, ("classes2.dex", surface + runtime)))
            with self.assertRaisesRegex(ValueError, "AppSurface"):
                check_archive(apk(header, license_text), a2ui=True)
            for missing in (b"", widget):
                with self.assertRaisesRegex(ValueError, "AppointmentWidget|HomeWidgets"):
                    check_archive(apk(header, license_text, ("classes2.dex", surface + runtime + missing)), widgets=True)
            provider = widget + b"Ldev/andromancer/launcher/HomeWidgets;"
            alarm = b"Ldev/andromancer/launcher/WidgetAlarmKt;"
            plan = b"Ldev/andromancer/launcher/WidgetRefreshPlan;"
            complete = surface + runtime + provider + alarm + plan
            check_archive(apk(header, license_text, ("classes2.dex", complete)), widgets=True)
            transport = b"Ldev/andromancer/launcher/HuggingFaceTransport;"
            downloader = b"Ldev/andromancer/launcher/HubDownloads;"
            client = b"Lokhttp3/OkHttpClient;"
            required = complete + transport + downloader + client
            check_archive(apk(header, license_text, ("classes2.dex", required)), hub=True)
            for marker, name in ((downloader, "HubDownloads"), (client, "OkHttpClient")):
                with self.subTest(missing=name), self.assertRaisesRegex(ValueError, name):
                    check_archive(apk(header, license_text, ("classes2.dex", required.replace(marker, b""))), hub=True)
                with self.subTest(leaked=name), self.assertRaisesRegex(ValueError, name):
                    check_archive(apk(header, license_text, ("classes2.dex", complete + marker)), widgets=True)
            for mode, classes in (({"widgets": True}, complete), ({"hub": True}, required)):
                # Keep useful source locations while rejecting developer-specific build paths.
                location = b"llama.cpp-b6000/src/llama.cpp\0"
                extra = ("classes2.dex", classes)
                check_archive(apk(header + location, license_text, extra), **mode)
                for expected, local in ((b"4762ad7", b"abcdef0"), (b"0.0.6000", b"0.0.22")):
                    with self.subTest(mode=mode, metadata=expected), self.assertRaisesRegex(ValueError, "build version"):
                        check_archive(apk(header.replace(expected, local), license_text, extra), **mode)
                for directory in (b"Users", b"home"):
                    absolute = b"/" + directory + b"/example/project/.local/inference/" + location
                    with self.subTest(mode=mode, directory=directory), self.assertRaisesRegex(ValueError, "build path"):
                        check_archive(apk(header + absolute, license_text, extra), **mode)
                with self.subTest(mode=mode), self.assertRaisesRegex(ValueError, "debug Mac endpoint"):
                    check_archive(apk(header, license_text, ("classes2.dex", classes +
                                      b"http://127.0.0.1:18081/v1/chat/completions")), **mode)
            with self.assertRaisesRegex(ValueError, "HuggingFaceTransport"):
                check_archive(apk(header, license_text, ("classes2.dex", complete)), hub=True)
            for classes, mode in ((complete, {"widgets": True}),
                                  (surface + runtime, {"a2ui": True}), (b"", {})):
                with self.subTest(mode=mode), self.assertRaisesRegex(ValueError, "HuggingFaceTransport"):
                    check_archive(apk(header, license_text, ("classes2.dex", classes + transport)), **mode)
            with self.assertRaisesRegex(ValueError, "model"):
                check_archive(apk(header, license_text, ("assets/unexpected.GGUF", b"GGUF")), hub=True)
            for part in (alarm, plan):
                name = part.split(b"/")[-1].rstrip(b";").decode()
                with self.subTest(missing=name), self.assertRaisesRegex(ValueError, name):
                    check_archive(apk(header, license_text, ("classes2.dex", complete.replace(part, b""))), widgets=True)
                with self.subTest(extra=name), self.assertRaisesRegex(ValueError, name):
                    check_archive(apk(header, license_text, ("classes2.dex", surface + runtime + part)), a2ui=True)
                with self.subTest(extra_classic=name), self.assertRaisesRegex(ValueError, name):
                    check_archive(apk(header, license_text, ("classes2.dex", part)))
            for extra in (surface, runtime):
                with self.assertRaises(ValueError):
                    check_archive(apk(header, license_text, ("classes2.dex", extra)), a2ui=True)
                with self.assertRaises(ValueError):
                    check_archive(apk(header, license_text, ("classes2.dex", extra)))
            with self.assertRaisesRegex(ValueError, "AppCatalog"):
                check_archive(apk(header, license_text, ("classes2.dex", b"Ldev/andromancer/launcher/AppCatalog;")))
            with self.assertRaisesRegex(ValueError, "native library"):
                check_archive(apk(header, license_text, ("lib/arm64-v8a/extra.so", header)))
            with self.assertRaisesRegex(ValueError, "ARM64"):
                check_archive(apk(header[:18] + b"\x3e\x00", license_text))
            with self.assertRaisesRegex(ValueError, "license"):
                check_archive(apk(header, b""))

    def test_invalid_signature_stops_verification(self):
        with patch("scripts.verify_personal.subprocess.run", side_effect=subprocess.CalledProcessError(1, "apksigner")) as run:
            with self.assertRaises(subprocess.CalledProcessError):
                verify("invalid.apk")
            run.assert_called_once()
            command = run.call_args.args[0]
            self.assertEqual(command[0].name, "apksigner")
            self.assertEqual(command[1:], ("verify", "invalid.apk"))
            self.assertTrue(run.call_args.kwargs["check"])
