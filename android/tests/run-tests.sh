#!/usr/bin/env bash
# Desktop-JVM + node tests for GlideBrowser pure logic and injected JS.
set -euo pipefail
cd "$(dirname "$0")/.."

JAVA_HOME="${JAVA_HOME:-$HOME/workspace/.cache/jdk}"
if [ ! -x "$JAVA_HOME/bin/javac" ] && [ -x "$HOME/workspace/7zip-apk/env/jdk17/bin/javac" ]; then
  JAVA_HOME="$HOME/workspace/7zip-apk/env/jdk17"
fi
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
ANDROID_JAR="$(ls -d "$HOME"/workspace/.cache/android-sdk/platforms/android-*/android.jar | sort -V | tail -1)"
# Real org.json for the desktop JVM (android.jar only has stubs).
JSON_JAR=/tmp/glide-json.jar
if [ ! -f "$JSON_JAR" ]; then
  curl -fsSL -o "$JSON_JAR" \
    "https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar"
fi
OUT=/tmp/glide-harness-classes
rm -rf "$OUT"
mkdir -p "$OUT"

javac -encoding UTF-8 -cp "$JSON_JAR:$ANDROID_JAR" -d "$OUT" \
  app/src/main/java/io/github/shivytyahoo/glidebrowser/Candidate.java \
  app/src/main/java/io/github/shivytyahoo/glidebrowser/SniffLogic.java \
  app/src/main/java/io/github/shivytyahoo/glidebrowser/AdShield.java \
  app/src/main/java/io/github/shivytyahoo/glidebrowser/core/HttpUtil.java \
  app/src/main/java/io/github/shivytyahoo/glidebrowser/core/PageSourceExtractor.java \
  app/src/main/java/io/github/shivytyahoo/glidebrowser/vpn/StealthLink.java \
  app/src/main/java/io/github/shivytyahoo/glidebrowser/vpn/PoolClient.java \
  tests/Harness.java tests/PrintInjectJs.java

java -cp "$OUT:$JSON_JAR:$ANDROID_JAR" Harness

java -cp "$OUT:$JSON_JAR:$ANDROID_JAR" PrintInjectJs > /tmp/glide-inject.js
node --check /tmp/glide-inject.js
echo "injectJs syntax OK ($(wc -c < /tmp/glide-inject.js) bytes)"
node tests/AdShieldJsTest.js /tmp/glide-inject.js

# Sniff JS embedded in MainActivity: extract, syntax-check, fake-DOM test.
python3 - <<'PYEOF'
import json, pathlib, re
src = pathlib.Path('app/src/main/java/io/github/shivytyahoo/glidebrowser/MainActivity.java').read_text()
m = re.search(r'private static final String SNIFF_JS =(.*?);\n\n    private String cleanCandidateUrl', src, re.S)
assert m, 'SNIFF_JS not found'
parts = re.findall(r'"(?:[^"\\]|\\.)*"', m.group(1))
js = ''.join(json.loads(part) for part in parts)
pathlib.Path('/tmp/glide-sniff.js').write_text(js)
print('sniffJs extracted', len(js), 'bytes')
PYEOF
node --check /tmp/glide-sniff.js
echo "sniffJs syntax OK"
node tests/SniffJsTest.js /tmp/glide-sniff.js

# Static thread-safety check (1.2.3 crash: WebView.getSettings()
# called on glide-derived/glide-api background threads). No WebView
# or View call may appear inside a `new Thread(...)` body except
# inside a nested handler.post(...) runnable (main thread).
python3 - <<'PYEOF'
import pathlib, re, sys
bad = []
for path in pathlib.Path('app/src/main/java').rglob('*.java'):
    src = path.read_text()
    for m in re.finditer(r'new Thread\(new Runnable\(\) \{', src):
        i = m.end(); depth = 1; j = i
        while j < len(src) and depth:
            if src[j] == '{': depth += 1
            elif src[j] == '}': depth -= 1
            j += 1
        body = src[i:j]
        # blank out handler.post(...) / postDelayed nested runnables
        for pm in list(re.finditer(r'handler\.post(?:Delayed)?\(new Runnable\(\) \{', body)):
            k = pm.end(); d = 1; e = k
            while e < len(body) and d:
                if body[e] == '{': d += 1
                elif body[e] == '}': d -= 1
                e += 1
            body = body[:pm.start()] + ' ' * (e - pm.start()) + body[e:]
        for pat in (r'\.web\.', r'getSettings\(\)', r'evaluateJavascript',
                    r'\.loadUrl\(', r'updateVideoChip\(\)',
                    r'rebindPlaying\(', r'\.setVisibility\(',
                    r'\.setText\(', r'toast\('):
            for hit in re.finditer(pat, body):
                line = src[:m.start()].count('\n') + 1
                bad.append(f'{path}:{line} thread body contains {pat}')
if bad:
    print('THREAD-SAFETY FAIL'); [print(' ', b) for b in bad]; sys.exit(1)
print('thread-safety static check OK (no WebView/View in background threads)')
PYEOF
