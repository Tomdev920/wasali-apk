#!/usr/bin/env bash
# Builds a plain Android WebView APK around a web app: a zip of HTML/CSS/JS,
# a single HTML file, or a live link. No Gradle and no Flutter: the APK is
# assembled with aapt2 + javac + d8 + apksigner, so nothing has to be downloaded.
set -euo pipefail

fail() { echo "::error::$*"; exit 1; }

BUILD_ID="${BUILD_ID:-}"
MODE="${MODE:-local}"
TARGET_URL="${TARGET_URL:-}"
APP_NAME="${APP_NAME:-}"
PERMS="${PERMS:-}"
DIST_BRANCH="${DIST_BRANCH:-webdist}"

[[ "$BUILD_ID" =~ ^[a-z0-9]{6,40}$ ]] || fail "Invalid build id."
case "$MODE" in
  local|url) ;;
  *) fail "Unknown build mode: $MODE" ;;
esac
if [ "$MODE" = "url" ]; then
  case "$TARGET_URL" in
    http://*|https://*) ;;
    *) fail "The link must start with http:// or https://" ;;
  esac
fi

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="$(mktemp -d "${RUNNER_TEMP:-/tmp}/webview.XXXXXXXX")"
trap 'rm -rf -- "$WORK"' EXIT
mkdir -p "$WORK/src/com/apkforge/webapp" "$WORK/res/mipmap-xxhdpi" "$WORK/assets/www" \
         "$WORK/classes" "$WORK/dex" "$WORK/out"

REMOTE="https://x-access-token:${GH_TOKEN}@github.com/${GITHUB_REPOSITORY}.git"

echo "::group::Android toolchain"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
[ -d "$SDK" ] || fail "The Android SDK is not present on this runner."
BT="$(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -n1)"
[ -n "${BT:-}" ] && [ -x "$BT/aapt2" ] || fail "No Android build-tools with aapt2 on this runner."
AJ="$(ls -d "$SDK"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -n1)"
[ -n "${AJ:-}" ] || fail "No android.jar on this runner."
echo "build-tools: $BT"
echo "android.jar: $AJ"
command -v javac >/dev/null || fail "javac is not available."
echo "::endgroup::"

SRC="$WORK/repo"
git clone -q --depth=1 --branch "$DIST_BRANCH" "$REMOTE" "$SRC" \
  || fail "Could not read the $DIST_BRANCH branch."
cd "$SRC"
if git cat-file -e "origin/$DIST_BRANCH:src/$BUILD_ID.png" 2>/dev/null; then
  git show "origin/$DIST_BRANCH:src/$BUILD_ID.png" > "$WORK/icon.png" || fail "Could not read the app icon."
fi
if [ "$MODE" = "local" ]; then
  echo "::group::Fetch the uploaded web files"
  KIND=""
  if git show "origin/$DIST_BRANCH:src/$BUILD_ID.zip" > "$WORK/upload.zip" 2>/dev/null; then
    KIND="zip"
  elif git show "origin/$DIST_BRANCH:src/$BUILD_ID.html" > "$WORK/upload.html" 2>/dev/null; then
    KIND="html"
  else
    fail "The page's upload for this build did not reach GitHub. Start the build again from the page."
  fi
  echo "Upload: $KIND"
  WWW="$WORK/assets/www"
  if [ "$KIND" = "zip" ]; then
    python3 "$ROOT/scripts/unpack_web.py" "$WORK/upload.zip" "$WWW" || fail "The site ZIP could not be extracted."
  else
    cp "$WORK/upload.html" "$WWW/index.html"
  fi
  echo "Files in the app: $(find "$WWW" -type f | wc -l)"
  echo "::endgroup::"
fi

echo "::group::Generate the Android project"
PKG="com.apkforge.web.w$(printf '%s' "$BUILD_ID" | tr -cd 'a-z0-9')"
python3 - "$WORK" "$PKG" "$APP_NAME" "$MODE" "$TARGET_URL" "$PERMS" "$ROOT/webview-template/native-feel.js" <<'PY'
import json, re, sys, xml.sax.saxutils as sx
from urllib.parse import urlsplit
from pathlib import Path

work, pkg, name, mode, url, perms, feel_script = sys.argv[1:8]
tokens = {t.strip().lower() for t in perms.replace(';', ',').split(',') if t.strip()}
name = (name or '').strip() or ('Web App' if mode == 'url' else 'My Web App')

if not re.fullmatch(r"[ -~\u00a0-\uffff]{1,80}", name) or name.startswith(('@', '?')):
    raise SystemExit('Enter a plain app name, up to 80 characters.')
if mode == 'url':
    uri = urlsplit(url)
    if not uri.hostname or uri.scheme not in ('http', 'https') or uri.username or uri.password or any(c.isspace() for c in url) or len(url) > 2048:
        raise SystemExit('Enter a valid HTTP or HTTPS link without credentials.')
lines, runtime = [], []
def add(x):
    if x not in lines:
        lines.append(x)

add('<uses-permission android:name="android.permission.INTERNET"/>')
add('<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>')
if 'mic' in tokens:
    add('<uses-permission android:name="android.permission.RECORD_AUDIO"/>')
    runtime.append('android.permission.RECORD_AUDIO')
    add('<uses-feature android:name="android.hardware.microphone" android:required="false"/>')
if 'camera' in tokens:
    add('<uses-permission android:name="android.permission.CAMERA"/>')
    runtime.append('android.permission.CAMERA')
    add('<uses-feature android:name="android.hardware.camera" android:required="false"/>')
if 'notif' in tokens:
    add('<uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>')
    runtime.append('android.permission.POST_NOTIFICATIONS')
if 'location' in tokens:
    add('<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION"/>')
    add('<uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION"/>')
    runtime.append('android.permission.ACCESS_FINE_LOCATION')
    runtime.append('android.permission.ACCESS_COARSE_LOCATION')

manifest = '''<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="%s" android:versionCode="1" android:versionName="1.0">
  <uses-sdk android:minSdkVersion="21" android:targetSdkVersion="34"/>
%s
  <application android:label="%s" android:icon="@mipmap/ic_launcher"
      android:allowBackup="false" android:supportsRtl="true"
      android:hardwareAccelerated="true" android:usesCleartextTraffic="true">
    <activity android:name="com.apkforge.webapp.MainActivity" android:exported="true"
        android:theme="@android:style/Theme.DeviceDefault.NoActionBar"
        android:windowSoftInputMode="adjustResize"
        android:configChanges="orientation|screenSize|keyboardHidden|screenLayout|smallestScreenSize|uiMode">
      <intent-filter>
        <action android:name="android.intent.action.MAIN"/>
        <category android:name="android.intent.category.LAUNCHER"/>
      </intent-filter>
    </activity>
  </application>
</manifest>
''' % (pkg, '\n'.join('  ' + l for l in lines), sx.escape(name, {'"': '&quot;'}))

open(work + '/AndroidManifest.xml', 'w', encoding='utf-8').write(manifest)

def jstr(s):
    return json.dumps(s, ensure_ascii=True)

config = '''package com.apkforge.webapp;

final class Config {
    static final String MODE = %s;
    static final String START_URL = %s;
    static final String[] PERMISSIONS = {%s};
    static final boolean FILES = %s;
    static final boolean NOTIF = %s;
    static final boolean NATIVE_FEEL = %s;
    static final String NATIVE_FEEL_JS = %s;
}
''' % (jstr(mode), jstr(url), ', '.join(jstr(p) for p in runtime), str('files' in tokens).lower(), str('notif' in tokens).lower(), str('web-feel' not in tokens).lower(),
       jstr(Path(feel_script).read_text(encoding='utf-8') if 'web-feel' not in tokens else ''))
open(work + '/src/com/apkforge/webapp/Config.java', 'w', encoding='utf-8').write(config)
print('package: %s' % pkg)
print('name: %s' % name)
print('permissions requested at runtime: %s' % (', '.join(runtime) or 'none'))
PY

cp "$ROOT/webview-template/src/com/apkforge/webapp/MainActivity.java" "$WORK/src/com/apkforge/webapp/MainActivity.java"
if [ -f "$WORK/icon.png" ]; then
  ICON_PY=python3
  if ! python3 -c 'from PIL import Image, ImageOps' 2>/dev/null; then
    python3 -m venv "$WORK/icon-env"
    ICON_PY="$WORK/icon-env/bin/python"
    "$ICON_PY" -m pip install --disable-pip-version-check --quiet 'Pillow==12.2.0'
  fi
  "$ICON_PY" "$ROOT/scripts/custom_web_icon.py" "$WORK/icon.png" "$WORK/res" \
    || fail "The app icon must be a valid, square PNG."
else
  python3 "$ROOT/scripts/make_icon.py" "$WORK/res/mipmap-xxhdpi/ic_launcher.png" 432
fi
echo "::endgroup::"

echo "::group::Compile and package"
cd "$WORK"
javac --release 11 -nowarn -classpath "$AJ" -d "$WORK/classes" \
  "$WORK/src/com/apkforge/webapp/Config.java" "$WORK/src/com/apkforge/webapp/MainActivity.java" \
  || fail "The WebView code did not compile."
"$BT/d8" --min-api 21 --lib "$AJ" --output "$WORK/dex" \
  $(find "$WORK/classes" -name '*.class') || fail "dexing failed."
"$BT/aapt2" compile --dir "$WORK/res" -o "$WORK/res.zip" || fail "aapt2 compile failed."
"$BT/aapt2" link -o "$WORK/base.apk" -I "$AJ" --manifest "$WORK/AndroidManifest.xml" \
  -A "$WORK/assets" -R "$WORK/res.zip" --auto-add-overlay \
  --min-sdk-version 21 --target-sdk-version 34 --version-code 1 --version-name 1.0 \
  || fail "aapt2 link failed."
(cd "$WORK/dex" && zip -q "$WORK/base.apk" classes.dex) || fail "Could not add the code to the APK."
"$BT/zipalign" -f 4 "$WORK/base.apk" "$WORK/aligned.apk" || fail "zipalign failed."
keytool -genkeypair -keystore "$WORK/debug.jks" -storetype JKS -storepass apkforge \
  -keypass apkforge -alias apkforge -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=APK Forge Test Build"
"$BT/apksigner" sign --ks "$WORK/debug.jks" --ks-pass pass:apkforge --key-pass pass:apkforge \
  --ks-key-alias apkforge --out "$WORK/app-release.apk" "$WORK/aligned.apk" \
  || fail "Signing the APK failed."
"$BT/apksigner" verify "$WORK/app-release.apk" || fail "The signed APK did not verify."
echo "APK contents:"
unzip -l "$WORK/app-release.apk" | tail -n 6
echo "::endgroup::"

echo "::group::Publish to $DIST_BRANCH"
BYTES="$(stat -c%s "$WORK/app-release.apk")"
OUT="$WORK/out/repo"
git clone -q --depth=1 --branch "$DIST_BRANCH" "$REMOTE" "$OUT" || fail "Could not open the output branch."
cd "$OUT"
mkdir -p "$BUILD_ID"
cp "$WORK/app-release.apk" "$BUILD_ID/app-release.apk"
BUILD_ID="$BUILD_ID" BYTES="$BYTES" MODE="$MODE" APP_NAME="$APP_NAME" PERMS="$PERMS" TARGET_URL="$TARGET_URL" \
python3 - > "$BUILD_ID/status.json" <<'PY'
import json, os, datetime
print(json.dumps({
    'build_id': os.environ['BUILD_ID'],
    'ok': True,
    'bytes': int(os.environ['BYTES']),
    'mode': os.environ['MODE'],
    'app_name': os.environ['APP_NAME'],
    'permissions': [p for p in os.environ['PERMS'].replace(';', ',').split(',') if p.strip() and p != 'web-feel'],
    'native_feel': 'web-feel' not in os.environ['PERMS'].replace(';', ',').lower().split(','),
    'finished': datetime.datetime.utcnow().strftime('%Y-%m-%dT%H:%M:%SZ'),
}, ensure_ascii=False))
PY
rm -f "src/$BUILD_ID.zip" "src/$BUILD_ID.html" "src/$BUILD_ID.png"
git add -A
if git diff --cached --quiet; then
  echo "Nothing new to publish"
else
  git -c user.name=apk-forge -c user.email=actions@users.noreply.github.com commit -q -m "webview $BUILD_ID"
  pushed=0
  for attempt in 1 2 3; do
    if git push -q origin "HEAD:$DIST_BRANCH"; then pushed=1; break; fi
    echo "Push rejected, retrying ($attempt)"
    git fetch -q --depth=1 origin "$DIST_BRANCH" || true
    git rebase -q FETCH_HEAD || { git rebase --abort || true; }
    sleep 2
  done
  [ "$pushed" = "1" ] || fail "Could not publish the APK to the $DIST_BRANCH branch."
  echo "Published $BUILD_ID ($BYTES bytes)"
fi
echo "::endgroup::"
echo "APK ready: $BUILD_ID/app-release.apk ($BYTES bytes)"
