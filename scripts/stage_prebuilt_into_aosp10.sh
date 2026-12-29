#!/usr/bin/env bash
# Stage the Project Daily DrivrR (+ Black Boxx) prebuilt kernel bundle into clean AOSP 10 tree.
# Usage: ./scripts/stage_prebuilt_into_aosp10.sh /home/beright1976/aosp10
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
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

echo "[2/4] Staging Image.gz-dtb, dtb.img, dtbo.img, and 5 signed connectivity .ko modules..."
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

echo "[4/4] Appending Daily DrivrR device node rules to ueventd.mt6765.rc if not present..."
if ! grep -q "/dev/i2c-4" "${UEVENT_DST}" 2>/dev/null; then
  printf "\n" >> "${UEVENT_DST}"
  cat "${REPO_ROOT}/prebuilt/rootdir/ueventd.daily_driver.rc" >> "${UEVENT_DST}"
fi

cat <<EOF

Staging complete! Operator build & flash commands:

1. Build matching boot, dtbo, vendor, super, and vbmeta images in ${AOSP10_DIR}:
   cd "${AOSP10_DIR}"
   source build/envsetup.sh
   lunch aosp_c17s-userdebug
   m -j4 bootimage dtboimage vendorimage superimage vbmetaimage

2. Flash via fastboot (NEVER use 'fastboot boot' on MT6765 LK):
   adb reboot bootloader
   fastboot flash boot out/target/product/c17s/boot.img
   fastboot flash dtbo out/target/product/c17s/dtbo.img
   fastboot flash super out/target/product/c17s/super.img
   fastboot flash vbmeta out/target/product/c17s/vbmeta.img
   fastboot flash vbmeta_system out/target/product/c17s/vbmeta_system.img
   fastboot flash vbmeta_vendor out/target/product/c17s/vbmeta_vendor.img
   fastboot reboot

3. Once Android boots, verify live PixArt PAR2802QN hardware handshake:
   adb shell 'su 0 /data/local/tmp/daily_drivrr/c17s_coproc_cli probe'
EOF
