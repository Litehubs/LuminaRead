#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 3 ]]; then
    echo "Usage: bash packaging/check-install-linux.sh BASELINE.deb CANDIDATE.deb TEST_CLASSES_DIR" >&2
    exit 2
fi

if [[ ! -f "$1" || ! -f "$2" ]]; then
    echo 'The baseline and candidate Debian packages must both exist.' >&2
    exit 2
fi
if [[ ! -f "$3/com/luminaread/InstallProfile.class" || ! -f "$3/com/luminaread/RegressionSmokeTest.class" ]]; then
    echo "The installer smoke test classes are missing from $3." >&2
    exit 2
fi

absolute_package_path() {
    local package_directory
    package_directory=$(cd -- "$(dirname -- "$1")" && pwd -P)
    printf '%s/%s\n' "$package_directory" "$(basename -- "$1")"
}

baseline=$(absolute_package_path "$1")
candidate=$(absolute_package_path "$2")
test_classes=$(cd -- "$3" && pwd -P)

docker run --rm -i --platform linux/amd64 -e LC_ALL=C -e DEBIAN_FRONTEND=noninteractive \
    -v "$baseline:/tmp/luminaread-baseline.deb:ro" \
    -v "$candidate:/tmp/luminaread-candidate.deb:ro" \
    -v "$test_classes:/tmp/luminaread-test-classes:ro" debian:12-slim bash -s <<'CONTAINER'
set -euo pipefail

baseline=/tmp/luminaread-baseline.deb
candidate=/tmp/luminaread-candidate.deb
desktop_entry=/usr/share/applications/luminaread.desktop

for package in "$baseline" "$candidate"; do
    if [[ $(dpkg-deb --field "$package" Package) != luminaread ||
          $(dpkg-deb --field "$package" Architecture) != amd64 ]]; then
        echo "Expected an amd64 luminaread package: $package" >&2
        exit 1
    fi
done
baseline_version=$(dpkg-deb --field "$baseline" Version)
candidate_version=$(dpkg-deb --field "$candidate" Version)
if ! dpkg --compare-versions "$baseline_version" lt "$candidate_version"; then
    echo "The candidate version $candidate_version must be newer than $baseline_version." >&2
    exit 1
fi

install_package() {
    local package=$1 expected_version=$2 installed_files installed_version
    apt-get install -y --no-install-recommends "$package"
    installed_version=$(dpkg-query --showformat='${db:Status-Status} ${Version}' --show luminaread)
    if [[ $installed_version != "installed $expected_version" ]]; then
        echo "Expected installed version $expected_version, got $installed_version." >&2
        exit 1
    fi
    installed_files=$(dpkg -L luminaread)
    launcher=$(grep '/bin/LuminaRead$' <<< "$installed_files")
    java=$(grep '/runtime/bin/java$' <<< "$installed_files")
    jar=$(grep '/app/LuminaRead\.jar$' <<< "$installed_files")
    test -x "$launcher"
    test -x "$java"
    test -f "$jar"
    grep -Fx "Exec=$launcher" "$desktop_entry"
}

launch_with_profile() {
    local profile=$1 lock="$1/.luminaread/library.lock"
    rm -f -- "$lock"
    runuser -u nobody -- env HOME="$profile" \
        JAVA_TOOL_OPTIONS="-Djava.awt.headless=true -Duser.home=$profile" timeout 30s "$launcher"
    test -f "$lock"
}

run_installed_java() {
    local profile=$1
    shift
    runuser -u nobody -- env HOME="$profile" timeout 120s "$java" \
        "-Duser.home=$profile" -Djava.awt.headless=true -Dluminaread.debugPdf=true \
        -cp "/tmp/luminaread-test-classes:$jar" "$@"
}

apt-get update -qq
profile=$(mktemp -d)
fresh_profile=$(mktemp -d)
chown nobody:nogroup "$profile" "$fresh_profile"

install_package "$baseline" "$baseline_version"
launch_with_profile "$profile"
run_installed_java "$profile" com.luminaread.InstallProfile seed
run_installed_java "$profile" com.luminaread.InstallProfile verify

install_package "$candidate" "$candidate_version"
launch_with_profile "$profile"
run_installed_java "$profile" com.luminaread.InstallProfile verify

launch_with_profile "$fresh_profile"
test -f "$fresh_profile/LuminaRead_Books/White_Nights_Demo.fb2"
test -f "$fresh_profile/LuminaRead_Books/LuminaRead_Guide.md"
run_installed_java "$fresh_profile" com.luminaread.RegressionSmokeTest

find "$profile" -type f -print0 | sort -z | xargs -0 sha256sum > /tmp/luminaread-profile.sha256
apt-get remove -y luminaread
test ! -e "$launcher"
test ! -e "$desktop_entry"
sha256sum --check --quiet /tmp/luminaread-profile.sha256
echo "PASS Debian 12 install, upgrade from $baseline_version to $candidate_version, and uninstall"
CONTAINER
