#!/usr/bin/env python3
"""Render release notes, replacing platform version markers without changing the template layout."""

from pathlib import Path
import re
import sys

template_path = Path(".github/release-notes-template.md")
output_path = Path("Android/release-assets/release-info.txt")

android_gradle = Path("Android/app/build.gradle.kts").read_text(encoding="utf-8")
windows_gradle = Path("Windows/build.gradle.kts").read_text(encoding="utf-8")

android_name = re.search(r'versionName\s*=\s*"([^"]+)"', android_gradle)
android_code = re.search(r'versionCode\s*=\s*(\d+)', android_gradle)
windows_version = re.search(r'^version\s*=\s*"([^"]+)"', windows_gradle, re.MULTILINE)

if not all((android_name, android_code, windows_version)):
    sys.exit("No se pudieron leer las versiones configuradas de Android y Windows.")

content = template_path.read_text(encoding="utf-8")
replacements = {
    "{{ANDROID_VERSION}}": android_name.group(1),
    "{{ANDROID_VERSION_CODE}}": android_code.group(1),
    "{{WINDOWS_VERSION}}": windows_version.group(1),
}
for marker, value in replacements.items():
    if content.count(marker) != 4:
        sys.exit(f"El marcador {marker} debe aparecer exactamente cuatro veces en la plantilla (tarjetas, compatibilidad, Important y guía de instalación).")
    content = content.replace(marker, value)

if "{{" in content or "}}" in content:
    sys.exit("La plantilla contiene marcadores sin reemplazar.")

output_path.parent.mkdir(parents=True, exist_ok=True)
output_path.write_text(content, encoding="utf-8", newline="\n")
print(
    f"README de release generado: Android {android_name.group(1)} "
    f"(VersionCode {android_code.group(1)}), Windows {windows_version.group(1)}"
)
