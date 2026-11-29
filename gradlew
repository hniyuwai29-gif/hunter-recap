#!/bin/sh
set -eu

root=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
jar="$root/gradle/wrapper/gradle-wrapper.jar"
digest=81a82aaea5abcc8ff68b3dfcb58b3c3c429378efd98e7433460610fecd7ae45f
url=https://raw.githubusercontent.com/gradle/gradle/v8.13.0/gradle/wrapper/gradle-wrapper.jar

verify() {
    if command -v sha256sum >/dev/null 2>&1; then
        actual=$(sha256sum < "$1")
    else
        actual=$(shasum -a 256 < "$1")
    fi
    [ "${actual%% *}" = "$digest" ]
}

if [ ! -f "$jar" ] || ! verify "$jar"; then
    tmp=$(mktemp "$jar.XXXXXX")
    trap 'rm -f "$tmp"' EXIT
    curl -fsSL "$url" -o "$tmp"
    verify "$tmp" || { echo "Gradle wrapper checksum mismatch" >&2; exit 1; }
    mv "$tmp" "$jar"
fi

exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -classpath "$jar" org.gradle.wrapper.GradleWrapperMain "$@"
