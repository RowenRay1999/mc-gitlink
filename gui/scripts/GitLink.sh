#!/usr/bin/env sh
# GitLink GUI launcher (Linux / macOS). Finds a Java 17+ runtime (PATH, JAVA_HOME or the Minecraft launcher's) and starts the client.
cd "$(dirname "$0")" || exit 1
JAR="GitLink.jar"
if [ ! -f "$JAR" ]; then
    echo "[GitLink] 未找到 $JAR，请把本脚本和 jar 放在同一目录。"
    exit 1
fi

# 1) the Java runtime shipped inside the package (runtime/), when present - nothing else is needed
if [ -x "$PWD/runtime/bin/java" ]; then
    exec "$PWD/runtime/bin/java" -jar "$JAR" "$@"
fi

find_java() {
    for candidate in "$@"; do
        [ -n "$candidate" ] || continue
        command -v "$candidate" >/dev/null 2>&1 || [ -x "$candidate" ] || continue
        version=$("$candidate" -version 2>&1 | awk -F'"' '/version/ { print $2; exit }')
        [ -n "$version" ] || continue
        major=${version%%.*}
        if [ "$major" = "1" ]; then
            rest=${version#*.}
            major=${rest%%.*}
        fi
        major=${major%%[!0-9]*}
        if [ "${major:-0}" -ge 17 ] 2>/dev/null; then
            printf '%s\n' "$candidate"
            return 0
        fi
    done
    return 1
}

HOME_DIR="$HOME"
JAVA_BIN=$(find_java "${JAVA_HOME:+$JAVA_HOME/bin/java}" java \
    "$HOME_DIR"/.minecraft/runtime/*/linux*/java \
    "$HOME_DIR"/.minecraft/runtime/*/linux*/bin/java \
    "$HOME_DIR"/.minecraft/runtime/*/mac-os*/java \
    "$HOME_DIR"/.minecraft/runtime/*/mac-os*/bin/java \
    "$HOME_DIR"/Library/Application\ Support/minecraft/runtime/*/mac-os*/java \
    "$HOME_DIR"/.minecraft/runtime/*/mac-os-arm64/java \
    /usr/lib/jvm/*/bin/java 2>/dev/null)
if [ -z "$JAVA_BIN" ]; then
    echo "[GitLink] 未找到 Java 17 或更高版本。请安装 Java 17+（https://adoptium.net）后重试。"
    exit 1
fi

exec "$JAVA_BIN" -jar "$JAR" "$@"
