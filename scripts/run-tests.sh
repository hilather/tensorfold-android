#!/bin/sh
set -eu
cd "$(dirname "$0")/.."

JAVAC="${JAVA_HOME:+$JAVA_HOME/bin/}javac"
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"

ANDROID_JAR="${ANDROID_JAR:-}"
if [ -z "$ANDROID_JAR" ]; then
    for sdk in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "$HOME/.local/opt/android-sdk" "$HOME/Android/Sdk"; do
        if [ -n "$sdk" ] && [ -d "$sdk/platforms" ]; then
            cand=$(ls -d "$sdk"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -n 1 || true)
            if [ -n "$cand" ]; then ANDROID_JAR="$cand"; break; fi
        fi
    done
fi
if [ -z "$ANDROID_JAR" ] || [ ! -f "$ANDROID_JAR" ]; then
    echo "Set ANDROID_HOME or ANDROID_JAR to a valid android.jar" >&2
    exit 1
fi

JSON_JAR="${ORG_JSON_JAR:-/tmp/tf-test-org-json.jar}"
if [ ! -f "$JSON_JAR" ]; then
    curl -fsSL "https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar" -o "$JSON_JAR"
fi

out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT HUP INT TERM

SRC="app/src/main/java/com/thinkoff/tensorfold"
"$JAVAC" -cp "$JSON_JAR:$ANDROID_JAR" -d "$out" \
    "$SRC/AppInfo.java" \
    "$SRC/DraftHeadBuilder.java" \
    "$SRC/SpeechText.java" \
    "$SRC/RichText.java" \
    "$SRC/ChatContext.java" \
    "$SRC/ChatStore.java" \
    "$SRC/ConnectHttp.java" \
    "$SRC/EngineSetup.java" \
    "$SRC/ModelCheck.java" \
    "$SRC/ModelDownloader.java" \
    "$SRC/NotesMemory.java" \
    "$SRC/EngineBridge.java" \
    "$SRC/PerfStats.java" \
    "$SRC/Pace.java" \
    "$SRC/SecurePrefs.java" \
    "$SRC/ThinkParser.java" \
    "$SRC/WebSecurity.java" \
    "$SRC/WebTools.java" \
    "$SRC/AgentTools.java" \
    "$SRC/MemoryCleaner.java" \
    tests/SpeechTextTest.java \
    tests/RichTextTest.java \
    tests/AgentToolsParseTest.java \
    tests/ChatContextTest.java \
    tests/ChatStoreTest.java \
    tests/ConnectHttpTest.java \
    tests/ModelCheckTest.java \
    tests/NotesMemoryTest.java \
    tests/ManifestSchemaTest.java \
    tests/ThinkParserTest.java \
    tests/WebToolsTest.java \
    tests/PerfSettingsTest.java \
    tests/MemoryCleanerTest.java \
    tests/DraftHeadBuilderTest.java

for cls in SpeechTextTest RichTextTest AgentToolsParseTest ChatContextTest ChatStoreTest ConnectHttpTest ModelCheckTest ManifestSchemaTest ThinkParserTest WebToolsTest PerfSettingsTest DraftHeadBuilderTest MemoryCleanerTest; do
    "$JAVA" -cp "$out:$JSON_JAR:$ANDROID_JAR" "com.thinkoff.tensorfold.$cls"
done
"$JAVA" -cp "$out:$JSON_JAR:$ANDROID_JAR" com.thinkoff.tensorfold.NotesMemoryTest tests/notes-golden.json
sh scripts/test-voice-text.sh
