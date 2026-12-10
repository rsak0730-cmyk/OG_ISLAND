#!/usr/bin/env python3
"""Static structural checks for this Android project (not a Kotlin/Gradle build)."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
ANDROID = "{http://schemas.android.com/apk/res/android}"


def require(condition: bool, message: str) -> None:
    if not condition:
        raise AssertionError(message)


def main() -> int:
    manifest_path = ROOT / "app/src/main/AndroidManifest.xml"
    manifest = ET.parse(manifest_path).getroot()
    app = manifest.find("application")
    require(app is not None, "AndroidManifest.xml has no application")
    permissions = {node.attrib.get(ANDROID + "name") for node in manifest.findall("uses-permission")}
    for permission in (
        "android.permission.INTERNET",
        "android.permission.SYSTEM_ALERT_WINDOW",
        "android.permission.FOREGROUND_SERVICE",
        "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
        "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION",
        "android.permission.POST_NOTIFICATIONS",
        "android.permission.BLUETOOTH_CONNECT",
    ):
        require(permission in permissions, f"Missing permission declaration: {permission}")

    services = {node.attrib.get(ANDROID + "name"): node for node in app.findall("service")}
    overlay = services.get(".service.IslandOverlayService")
    recorder = services.get(".service.ScreenRecordingService")
    listener = services.get(".service.IslandNotificationListenerService")
    require(overlay is not None and overlay.attrib.get(ANDROID + "exported") == "false", "Overlay service declaration/export state is invalid")
    require(overlay.attrib.get(ANDROID + "foregroundServiceType") == "specialUse", "Overlay service must declare specialUse FGS")
    require(recorder is not None and recorder.attrib.get(ANDROID + "exported") == "false", "Screen recording service must be private")
    require(recorder.attrib.get(ANDROID + "foregroundServiceType") == "mediaProjection", "Screen recorder must declare mediaProjection FGS")
    require(listener is not None and listener.attrib.get(ANDROID + "exported") == "true", "Notification listener must be system-bindable")
    require(listener.attrib.get(ANDROID + "permission") == "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE", "Notification listener binding permission is missing")

    providers = {node.attrib.get(ANDROID + "name"): node for node in app.findall("provider")}
    recording_provider = providers.get(".service.ScreenRecordingFileProvider")
    require(recording_provider is not None and recording_provider.attrib.get(ANDROID + "exported") == "false", "Recording provider must not be exported")
    require(recording_provider.attrib.get(ANDROID + "grantUriPermissions") == "true", "Recording provider must grant content URIs explicitly")
    require(recording_provider.attrib.get(ANDROID + "authorities") == "${applicationId}.recordings", "Recording provider authority must follow the installed application ID")

    gradle = (ROOT / "app/build.gradle.kts").read_text()
    for text in ('compileSdk = 35', 'minSdk = 26', 'targetSdk = 35', 'versionName = "1.0.0"'):
        require(text in gradle, f"Missing expected Gradle setting: {text}")

    source = list((ROOT / "app/src/main/java").rglob("*.kt"))
    require(len(source) >= 10, "Expected modular Kotlin application sources")
    required_classes = {
        "IslandCanvasView.kt": "IslandCanvasView",
        "IslandOverlayService.kt": "class IslandOverlayService",
        "IslandNotificationListenerService.kt": "class IslandNotificationListenerService",
        "ScreenRecordingService.kt": "class ScreenRecordingService",
        "ScreenRecordingFileProvider.kt": "class ScreenRecordingFileProvider",
        "ActivityCoordinator.kt": "object ActivityCoordinator",
        "MediaSessionMonitor.kt": "class MediaSessionMonitor",
        "TimerEngine.kt": "object TimerEngine",
        "StopwatchEngine.kt": "object StopwatchEngine",
        "PixelMatrixEngine.kt": "object PixelMatrixEngine",
    }
    by_name = {path.name: path for path in source}
    for name, marker in required_classes.items():
        require(name in by_name and marker in by_name[name].read_text(), f"Missing implementation marker: {name}/{marker}")

    for path in (ROOT / "app/src/main/res").rglob("*.xml"):
        ET.parse(path)

    require((ROOT / "gradle/wrapper/gradle-wrapper.jar").is_file(), "Gradle wrapper JAR is missing")
    require((ROOT / "gradle/wrapper/gradle-wrapper.properties").is_file(), "Gradle wrapper properties are missing")
    wrapper = (ROOT / "gradle/wrapper/gradle-wrapper.properties").read_text()
    require("gradle-8.11.1-bin.zip" in wrapper, "Unexpected Gradle wrapper distribution")
    require((ROOT / "gradlew").is_file(), "Unix Gradle wrapper script is missing")
    require((ROOT / "docs/PRIVACY_AND_PERMISSIONS.md").is_file(), "Permission/privacy disclosure is missing")

    print(f"PASS: parsed manifest and resources; validated {len(source)} Kotlin source files and Android project structure.")
    print("NOTE: this static check does not compile Kotlin, resolve Gradle plugins, run Android lint, or verify device behavior.")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (AssertionError, OSError, ET.ParseError) as error:
        print(f"FAIL: {error}", file=sys.stderr)
        sys.exit(1)
