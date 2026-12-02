#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 3 ]]; then
    echo 'Usage: check-install-mac.sh previous.jar candidate.dmg test-classes' >&2
    exit 2
fi
previous=$1
image=$2
tests=$3
work=$(mktemp -d "${TMPDIR:-/tmp}/luminaread-install.XXXXXX")
volume="$work/volume"
profile="$work/Library Profile"
app="$work/Applications/LuminaRead.app"
mounted=false

cleanup() {
    if $mounted && ! hdiutil detach "$volume"; then
        echo "Could not eject the test disk image at $volume" >&2
        return 1
    fi
    rm -rf "$work"
}
trap cleanup EXIT

mkdir "$volume" "$profile" "$work/Applications"
options=("-Duser.home=$profile" -Djava.awt.headless=true)
java "${options[@]}" -jar "$previous"
java "${options[@]}" -cp "$tests:$previous" com.luminaread.InstallProfile seed

hdiutil attach -readonly -nobrowse -mountpoint "$volume" "$image"
mounted=true
test "$(readlink "$volume/Applications")" = /Applications
ditto "$volume/LuminaRead.app" "$app"
hdiutil detach "$volume"
mounted=false

launcher="$app/Contents/MacOS/LuminaRead"
java="$app/Contents/runtime/Contents/Home/bin/java"
jar="$app/Contents/app/LuminaRead.jar"
test -x "$launcher"
test -x "$java"
test -f "$jar"
test "$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$app/Contents/Info.plist")" = com.luminaread.app
case "$image" in
    *-macos-arm64.dmg) arch=arm64 ;;
    *-macos-x64.dmg) arch=x86_64 ;;
    *) echo "Unexpected macOS asset name: $image" >&2; exit 1 ;;
esac
test "$(lipo -archs "$launcher")" = "$arch"
test "$(lipo -archs "$java")" = "$arch"

# LaunchServices is the route Finder uses. The isolated lock proves main ran.
test -f "$profile/.luminaread/library.lock"
rm "$profile/.luminaread/library.lock"
/usr/bin/open -n -W -g --env "JAVA_TOOL_OPTIONS=-Djava.awt.headless=true \"-Duser.home=$profile\"" \
    --stderr "$work/launcher.log" "$app"
cat "$work/launcher.log"
test -f "$profile/.luminaread/library.lock"
"$java" "${options[@]}" -cp "$tests:$jar" com.luminaread.InstallProfile verify

# Exercise the installed bundle's Java, including its child JVM for PDF rendering.
"$java" "${options[@]}" -Dluminaread.debugPdf=true \
    -cp "$tests:$jar" com.luminaread.RegressionSmokeTest
