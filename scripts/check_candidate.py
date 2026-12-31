#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Offline source checks. Gradle and a signed installation are separate checks."""
import re
from pathlib import Path
import xml.etree.ElementTree as ET

root = Path(__file__).resolve().parents[1]
app = root / 'android/app'
main = app / 'src/main'
src = main / 'kotlin/com/labsii/voices'
gradle = (app / 'build.gradle.kts').read_text()
for setting in ('applicationId = "com.labsii.voices"', 'versionName = "1.0.13"', 'versionCode = 122',
                'applicationIdSuffix = ".preview"', 'applicationIdSuffix = ".debug"',
                'initWith(getByName("release"))', 'isMinifyEnabled = true'):
    assert setting in gradle, setting
for xml in (app / 'src').rglob('*.xml'):
    ET.parse(xml)
manifest = ET.parse(main / 'AndroidManifest.xml')
name = '{http://schemas.android.com/apk/res/android}name'
launchers = [a.get(name) for a in manifest.findall('application/activity')
             if any(c.get(name) == 'android.intent.category.LAUNCHER' for c in a.findall('intent-filter/category'))]
assert launchers == ['.MainActivity'], launchers
assert any(a.get(name) == 'android.intent.action.TTS_SERVICE' for a in manifest.findall('application/service/intent-filter/action'))
for path in (main/'AndroidManifest.xml', root/'native/kokoro-82m/CMakeLists.txt',
             root/'android/scripts/prepare_assets.sh', app/'build.gradle.kts'):
    assert not re.search(r'(?i)lab\d+|_bench\b', path.read_text()), path
texts = {s.get('name') for f in (main/'res/values').glob('*.xml') for s in ET.parse(f).findall('string')}
for path in list(main.rglob('*.kt')) + list(main.rglob('*.java')):
    missing = set(re.findall(r'(?<!android\.)\bR\.string\.(\w+)', path.read_text())) - texts
    assert not missing, (path, missing)
locales = list((main/'res').glob('values*/interface.xml'))
assert len(locales) >= 6
for path in locales:
    localized = {s.get("name"):s.text for s in ET.parse(path).findall("string")}
    assert "Speech Central" in localized["reading_title"]
    assert localized["reading_buffer"]
    assert localized["reading_narration"]
    assert "Speech Central" in localized["reading_funding"]
    assert re.search(r"20\s*%", localized["reading_energy"]) and localized["reading_energy"].endswith("*")
    assert localized["reading_note"].startswith("*")
    if path.parent.name == "values":
        assert "funded entirely by Speech Central revenue" in localized["reading_funding"]
assert 'funded entirely by revenue from Speech Central' in (root/'README.md').read_text()
for activity in ('Main', 'Credits', 'VoiceSettings'):
    assert 'setSafeContent(' in (src/(activity+'Activity.kt')).read_text()
safe = (src/'SafeContent.kt').read_text()
assert all('WindowInsets.Type.'+item+'()' in safe for item in ('systemBars','displayCutout','ime'))
assert 'if (BuildConfig.DEBUG) addView(diagnosticsButton()' in (src/'MainActivity.kt').read_text()
assert 'if (diagnosticsEnabled) put("NNOPT_DIAGNOSTICS", "1")' in (src/'runner/KokoroSession.kt').read_text()
print(f'Candidate source checks passed for packaging, manifest, insets, {len(locales)} localizations and diagnostics')

prompts = list((main/'res').glob('values*/reading_prompt.xml'))
assert len(prompts) == 6
for prompt in prompts:
    strings = {item.attrib['name']: item.text for item in ET.parse(prompt).getroot()}
    assert all(strings[key] for key in ('reading_prompt_body', 'reading_settings', 'reading_later'))
assert 'android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS' not in (main/'AndroidManifest.xml').read_text()
print('Background reading resources and permission checks passed')
