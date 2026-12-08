#!/bin/sh
set -eu

repo_root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
box_binary=${BOX_BINARY:-"$repo_root/build/dist/box"}
bx_cli_module=${BX_CLI_MODULE:-"$HOME/.boxlang/modules/bx-cli"}
boxlang_source=${BOXLANG_SOURCE:-"$repo_root/src/cfml/system"}
volume="commandbox-cli-bootstrap-alpine-$RANDOM"

cleanup() {
	docker volume rm "$volume" >/dev/null 2>&1 || true
}
trap cleanup EXIT

docker run --rm \
	-v "$box_binary:/mnt/box:ro" \
	-v "$bx_cli_module:/root/.boxlang/modules/bx-cli" \
	-v "$boxlang_source:/mnt/host/c/Users/brad/Documents/GitHub/commandbox/src/cfml/system" \
	-v "$volume:/root/.CommandBox" \
	alpine:3.20 sh -s <<'CONTAINER_SCRIPT'
set -eu
echo "[alpine] Installing Java..."
apk add --no-cache openjdk21 curl unzip jq bash >/dev/null
cp /mnt/box /usr/local/bin/box
chmod 755 /usr/local/bin/box

export BOXLANG_INSTALL_HOME=/tmp/boxlang-test-install
rm -rf "$BOXLANG_INSTALL_HOME"
echo "[alpine] Running real installer smoke test..."
if ! /usr/local/bin/box -clidebug version > /tmp/box-output 2>&1; then
	cat /tmp/box-output
	exit 1
fi
cat /tmp/box-output
head -n1 /tmp/box-output | grep -Eq '^\[clidebug\] Bootstrap: Java CLI launcher \(CommandBoxCLIMain\) \| binary: .+ \| args: \[-clidebug, version\]$'
test -x "$BOXLANG_INSTALL_HOME/bin/boxlang"
echo "PASS: Alpine real installer"
CONTAINER_SCRIPT
