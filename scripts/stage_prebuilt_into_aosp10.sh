#!/usr/bin/env bash
# Stage the unified Project Black Boxx + Project Daily DrivrR prebuilt kernel bundle
# and BOTH ueventd rule sets into a clean LOKMAT APPLLP 5 MAX (C17S) AOSP 10 tree.
#
# Usage: ./scripts/stage_prebuilt_into_aosp10.sh /home/beright1976/aosp10
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
FACTORY_ROOT="$(cd "${REPO_ROOT}/.." && pwd)"
BLACK_BOXX_ROOT="${FACTORY_ROOT}/Project-Black-Boxx"
AOSP10_DIR="${1:-/home/beright1976/aosp10}"

if [[ ! -d "${AOSP10_DIR}/device/lokmat/c17s" ]]; then
  echo "Usage: $0 /path/to/aosp10"
  echo "Error: ${AOSP10_DIR}/device/lokmat/c17s not found."
  exit 1
fi

DEV_DIR="${AOSP10_DIR}/device/lokmat/c17s"
KERN_DST="${DEV_DIR}/prebuilts/kernel"
UEVENT_DST="${DEV_DIR}/rootdir/etc/ueventd.mt6765.rc"

echo "[1/4] Verifying Project Daily DrivrR package integrity..."
(cd "${REPO_ROOT}" && sha256sum -c SHA256SUMS --quiet)
echo "      SHA256SUMS OK."

echo "[2/4] Staging unified Black Boxx + Daily DrivrR Image.gz-dtb, dtb.img, dtbo.img, and 5 signed .ko modules..."
mkdir -p "${KERN_DST}/modules"
cp -f "${REPO_ROOT}/prebuilt/kernel/Image.gz-dtb" "${KERN_DST}/Image.gz-dtb"
cp -f "${REPO_ROOT}/prebuilt/kernel/dtb.img" "${KERN_DST}/dtb.img"
cp -f "${REPO_ROOT}/prebuilt/kernel/dtbo.img" "${KERN_DST}/dtbo.img"
cp -f "${REPO_ROOT}/prebuilt/kernel/modules/"*.ko "${KERN_DST}/modules/"

echo "[3/4] Refreshing ${KERN_DST}/SHA256SUMS..."
(
  cd "${KERN_DST}"
  sha256sum Image.gz-dtb dtb.img dtbo.img modules/*.ko > SHA256SUMS
  sha256sum -c SHA256SUMS
)

echo "[4/4] Staging unified ueventd.mt6765.rc (Project Black Boxx + Project Daily DrivrR)..."
if [[ -f "${BLACK_BOXX_ROOT}/prebuilt/rootdir/ueventd.mt6765.rc" ]]; then
  cp -f "${BLACK_BOXX_ROOT}/prebuilt/rootdir/ueventd.mt6765.rc" "${UEVENT_DST}"
fi
if ! grep -q "/dev/i2c-4" "${UEVENT_DST}" 2>/dev/null; then
  printf "\n" >> "${UEVENT_DST}"
  cat "${REPO_ROOT}/prebuilt/rootdir/ueventd.daily_driver.rc" >> "${UEVENT_DST}"
fi

# Verify ALL Black Boxx + Daily DrivrR device nodes are present (nothing dropped!)
for node in "/dev/hidg*" "/dev/ttyUSB*" "/dev/ttyACM*" "/dev/vhci" "/dev/rfcomm*" "/dev/i2c-4" "/dev/ttyS1" "/dev/gpiochip0"; do
  grep -Fq "${node}" "${UEVENT_DST}" || { echo "ERROR: Missing ${node} in ${UEVENT_DST}" >&2; exit 1; }
done
echo "      Verified all 8 Black Boxx + Daily DrivrR device nodes in ueventd.mt6765.rc."
