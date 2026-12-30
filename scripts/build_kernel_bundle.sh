#!/usr/bin/env bash
# Build isolated Black Boxx + Project Daily DrivrR kernel bundle (Image.gz-dtb, dtb.img, dtbo.img, 5 signed .ko modules)
# Never modifies android_kernel_lokmat_mt6765 or upstream_sources.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
FACTORY_ROOT="$(cd "${REPO_ROOT}/.." && pwd)"
AOSP_WORK="${FACTORY_ROOT}/LOKMAT_C17S_MT6765_aosp10"
AOSP10_DIR="${AOSP10_DIR:-/home/beright1976/aosp10}"

CLANG_BIN="${AOSP10_DIR}/prebuilts/clang/host/linux-x86/clang-r353983c/bin"
GCC_BIN="${AOSP10_DIR}/prebuilts/gcc/linux-x86/aarch64/aarch64-linux-android-4.9/bin"
MKDTIMG="${AOSP10_DIR}/prebuilts/misc/linux-x86/libufdt/mkdtimg"
MKDTBOIMG="${AOSP10_DIR}/system/libufdt/utils/src/mkdtboimg.py"
MOD_KEY="${AOSP_WORK}/local_keys/c17s_module_signing_key.pem"

WORK_SRC="/tmp/c17s_daily_src"
WORK_OUT="/tmp/c17s_daily_out"
WORK_EXT="/tmp/c17s_daily_ext"
OUT_BUNDLE="${REPO_ROOT}/prebuilt/kernel"

export PATH="${CLANG_BIN}:${GCC_BIN}:/usr/sbin:/sbin:${PATH}"
export ARCH=arm64
export SUBARCH=arm64
export CROSS_COMPILE="aarch64-linux-android-"
export CLANG_TRIPLE="aarch64-linux-gnu-"
NPROC="$(nproc)"

echo "[1/6] Preparing isolated kernel source & config..."
if [ ! -f "${WORK_SRC}/drivers/misc/c17s_coproc_pwr.c" ]; then
    rm -rf "${WORK_SRC}"
    cp -a "${AOSP_WORK}/android_kernel_lokmat_mt6765" "${WORK_SRC}"
    git -C "${WORK_SRC}" apply "${REPO_ROOT}/patches/0001-c17s-coproc-userspace-power-control.patch"
fi

if [ "${KEEP_OUT:-0}" != "1" ]; then
    rm -rf "${WORK_OUT}"
    mkdir -p "${WORK_OUT}/certs"
    cp -f "${AOSP_WORK}/out_kernel_c17s_ksu/.config" "${WORK_OUT}/.config"
    cat "${REPO_ROOT}/configs/daily_driver.fragment" >> "${WORK_OUT}/.config"
    # Point CONFIG_MODULE_SIG_KEY directly to persistent project key so kernel Makefile NEVER regenerates an ephemeral key
    sed -i "s|^CONFIG_MODULE_SIG_KEY=.*|CONFIG_MODULE_SIG_KEY=\"${MOD_KEY}\"|" "${WORK_OUT}/.config"
fi

make -C "${WORK_SRC}" O="${WORK_OUT}" \
    CC=clang HOSTCC=gcc HOSTCFLAGS="-fcommon" \
    olddefconfig

echo "=== Verifying Daily DrivrR Kconfig flags & persistent module signing key ==="
grep -E "^CONFIG_C17S_COPROC_PWR=y|^CONFIG_I2C_CHARDEV=y|^CONFIG_GPIOLIB=y|^CONFIG_BT_HCIUART_H4=y|^CONFIG_KSU=y|^CONFIG_MODULE_SIG_KEY=" "${WORK_OUT}/.config"

echo "[2/6] Compiling kernel Image.gz-dtb & DTBs (-j${NPROC})..."
make -C "${WORK_SRC}" O="${WORK_OUT}" \
    CC=clang HOSTCC=gcc HOSTCFLAGS="-fcommon" \
    -j"${NPROC}" Image.gz-dtb dtbs

echo "[3/6] Packaging dtb.img and dtbo.img..."
mkdir -p "${OUT_BUNDLE}/modules"
cp -f "${WORK_OUT}/arch/arm64/boot/Image.gz-dtb" "${OUT_BUNDLE}/Image.gz-dtb"

MTK_DTB="${WORK_OUT}/arch/arm64/boot/mtk.dtb"
if [ ! -f "${MTK_DTB}" ]; then
    MTK_DTB="${WORK_OUT}/arch/arm64/boot/dts/mediatek/mt6765.dtb"
fi
C17S_DTB="${WORK_OUT}/arch/arm64/boot/dts/mediatek/c17s.dtb"

cat > "${WORK_OUT}/dtbimg.cfg" <<EOF
${MTK_DTB}
 id=0
EOF
cat > "${WORK_OUT}/dtboimg.cfg" <<EOF
${C17S_DTB}
 id=0
EOF

if [ -x "${MKDTIMG}" ]; then
    "${MKDTIMG}" cfg_create "${OUT_BUNDLE}/dtb.img" "${WORK_OUT}/dtbimg.cfg"
    "${MKDTIMG}" cfg_create "${OUT_BUNDLE}/dtbo.img" "${WORK_OUT}/dtboimg.cfg"
else
    python2 "${MKDTBOIMG}" cfg_create "${OUT_BUNDLE}/dtb.img" "${WORK_OUT}/dtbimg.cfg"
    python2 "${MKDTBOIMG}" cfg_create "${OUT_BUNDLE}/dtbo.img" "${WORK_OUT}/dtboimg.cfg"
fi

echo "[4/6] Rebuilding all 5 MediaTek out-of-tree connectivity modules against exact Module.symvers..."
rm -rf "${WORK_EXT}"
cp -a "${AOSP_WORK}/out_kernel_c17s_ksu/ext_modules" "${WORK_EXT}"
CONN_BASE="${WORK_EXT}/vendor/mediatek/kernel_modules/connectivity"

# Ensure WEXT fix is present in gen4m copy if not already applied
if [ -d "${CONN_BASE}/wlan/core/gen4m" ]; then
    git -C "${CONN_BASE}/wlan/core/gen4m" apply --check "${FACTORY_ROOT}/Project-Black-Boxx/patches/0003-mtk-gen4m-wext-fix.patch" 2>/dev/null \
        && git -C "${CONN_BASE}/wlan/core/gen4m" apply "${FACTORY_ROOT}/Project-Black-Boxx/patches/0003-mtk-gen4m-wext-fix.patch" || true
fi

MOD_COMMON_FLAGS=(
    O="${WORK_OUT}"
    CC=clang HOSTCC=gcc HOSTCFLAGS="-fcommon"
    ARCH=arm64 CROSS_COMPILE=aarch64-linux-android- CLANG_TRIPLE=aarch64-linux-gnu-
    AUTOCONF_H="${WORK_OUT}/include/generated/autoconf.h"
    KERNEL_OUT="${WORK_OUT}"
    TOP="${WORK_EXT}"
    CONFIG_MTK_PLATFORM=mt6765
    TARGET_BOARD_PLATFORM=mt6765
)

# 4a. wmt_drv.ko
make -C "${WORK_SRC}" "${MOD_COMMON_FLAGS[@]}" M="${CONN_BASE}/common" \
    MTK_PLATFORM=mt6765 MTK_COMBO_CHIP=CONNAC clean || true
make -C "${WORK_SRC}" "${MOD_COMMON_FLAGS[@]}" M="${CONN_BASE}/common" \
    MTK_PLATFORM=mt6765 MTK_COMBO_CHIP=CONNAC -j"${NPROC}" modules

# 4b. wmt_chrdev_wifi.ko
make -C "${WORK_SRC}" "${MOD_COMMON_FLAGS[@]}" M="${CONN_BASE}/wlan/adaptor" \
    MTK_ANDROID_WMT=y KBUILD_EXTRA_SYMBOLS="${CONN_BASE}/common/Module.symvers" clean || true
make -C "${WORK_SRC}" "${MOD_COMMON_FLAGS[@]}" M="${CONN_BASE}/wlan/adaptor" \
    MTK_ANDROID_WMT=y KBUILD_EXTRA_SYMBOLS="${CONN_BASE}/common/Module.symvers" -j"${NPROC}" modules

# 4c. wlan_drv_gen4m.ko
make -C "${WORK_SRC}" "${MOD_COMMON_FLAGS[@]}" M="${CONN_BASE}/wlan/core/gen4m" \
    WLAN_CHIP_ID=6765 MTK_COMBO_CHIP=CONNAC MTK_ANDROID_WMT=y CONFIG_MTK_COMBO_WIFI_HIF=axi MODULE_NAME=wlan_drv_gen4m \
    KBUILD_EXTRA_SYMBOLS="${CONN_BASE}/common/Module.symvers ${CONN_BASE}/wlan/adaptor/Module.symvers" clean || true
make -C "${WORK_SRC}" "${MOD_COMMON_FLAGS[@]}" M="${CONN_BASE}/wlan/core/gen4m" \
    WLAN_CHIP_ID=6765 MTK_COMBO_CHIP=CONNAC MTK_ANDROID_WMT=y CONFIG_MTK_COMBO_WIFI_HIF=axi MODULE_NAME=wlan_drv_gen4m \
    KBUILD_EXTRA_SYMBOLS="${CONN_BASE}/common/Module.symvers ${CONN_BASE}/wlan/adaptor/Module.symvers" -j"${NPROC}" modules

# 4d. bt_drv.ko
BT_DIR="${CONN_BASE}/bt/mt66xx/legacy"
[ -d "${CONN_BASE}/bt/mt66xx/wmt" ] && BT_DIR="${CONN_BASE}/bt/mt66xx/wmt"
make -C "${WORK_SRC}" "${MOD_COMMON_FLAGS[@]}" M="${BT_DIR}" \
    KBUILD_EXTRA_SYMBOLS="${CONN_BASE}/common/Module.symvers" clean || true
make -C "${WORK_SRC}" "${MOD_COMMON_FLAGS[@]}" M="${BT_DIR}" \
    KBUILD_EXTRA_SYMBOLS="${CONN_BASE}/common/Module.symvers" -j"${NPROC}" modules

# 4e. gps_drv.ko
make -C "${WORK_SRC}" "${MOD_COMMON_FLAGS[@]}" M="${CONN_BASE}/gps" \
    KBUILD_EXTRA_SYMBOLS="${CONN_BASE}/common/Module.symvers" clean || true
make -C "${WORK_SRC}" "${MOD_COMMON_FLAGS[@]}" M="${CONN_BASE}/gps" \
    KBUILD_EXTRA_SYMBOLS="${CONN_BASE}/common/Module.symvers" -j"${NPROC}" modules

echo "[5/6] Stripping debug symbols BEFORE RSA-4096 SHA-256 signing all 5 .ko modules with persistent key..."
for ko in \
    "${CONN_BASE}/common/wmt_drv.ko" \
    "${CONN_BASE}/wlan/adaptor/wmt_chrdev_wifi.ko" \
    "${CONN_BASE}/wlan/core/gen4m/wlan_drv_gen4m.ko" \
    "${BT_DIR}/bt_drv.ko" \
    "${CONN_BASE}/gps/gps_drv.ko"; do
    base="$(basename "${ko}")"
    dst="${OUT_BUNDLE}/modules/${base}"
    cp -f "${ko}" "${dst}"
    aarch64-linux-android-strip --strip-debug "${dst}"
    "${WORK_OUT}/scripts/sign-file" sha256 "${MOD_KEY}" "${WORK_OUT}/certs/signing_key.x509" "${dst}"
done

echo "[6/6] Running strict static verification gates (merged DTB + persistent sig_key + symbols)..."
grep -q "c17s_coproc_pwr_probe" "${WORK_OUT}/System.map" && echo "GATE PASS: c17s_coproc_pwr_probe present in System.map"

# Gate 2: Merge dtb.img payload + dtbo.img payload and verify /c17s_coproc_pwr exists in MERGED DTB!
MERGED_DTB="${WORK_OUT}/merged_verify.dtb"
if command -v fdtoverlay >/dev/null 2>&1; then
    fdtoverlay -i "${MTK_DTB}" -o "${MERGED_DTB}" "${C17S_DTB}"
else
    "${WORK_SRC}/scripts/dtc/ufdt_apply_overlay" "${MTK_DTB}" "${C17S_DTB}" "${MERGED_DTB}"
fi
MERGED_DTS="$(dtc -I dtb -O dts "${MERGED_DTB}" 2>/dev/null)"
echo "${MERGED_DTS}" | grep -A 10 "c17s_coproc_pwr {" | grep -q 'compatible = "lokmat,c17s-coproc-pwr"' || {
    echo "GATE FAIL: /c17s_coproc_pwr missing in MERGED DTB!" >&2
    exit 1
}
echo "${MERGED_DTS}" | grep -A 10 "c17s_coproc_pwr {"
echo "GATE PASS: /c17s_coproc_pwr verified in MERGED DTB with resolved phandles!"

# Gate 3: Verify ALL 5 .ko modules carry exact persistent signing key serial (0A:3D:30:AB...)
EXPECTED_SERIAL="$(openssl x509 -in "${MOD_KEY}" -noout -serial | sed 's/^serial=//; s/\(..\)/\1:/g; s/:$//' | tr '[:lower:]' '[:upper:]')"
echo "Expected persistent module key serial: ${EXPECTED_SERIAL}"
for ko in "${OUT_BUNDLE}/modules/"*.ko; do
    base="$(basename "${ko}")"
    tail -c 64 "${ko}" | grep -qa "Module signature appended" || { echo "GATE FAIL: No CMS sig on ${base}" >&2; exit 1; }
    ACTUAL_KEY="$(modinfo -F sig_key "${ko}" 2>/dev/null | tr '[:lower:]' '[:upper:]')"
    echo "  ${base}: sig_key=${ACTUAL_KEY}"
    if [[ "${ACTUAL_KEY}" != "${EXPECTED_SERIAL}" ]]; then
        echo "GATE FAIL: ${base} sig_key (${ACTUAL_KEY}) != persistent key (${EXPECTED_SERIAL})!" >&2
        exit 1
    fi
done
echo "GATE PASS: All 5 .ko modules signed with exact persistent project key (${EXPECTED_SERIAL})!"

ls -lh "${OUT_BUNDLE}/Image.gz-dtb" "${OUT_BUNDLE}/dtb.img" "${OUT_BUNDLE}/dtbo.img" "${OUT_BUNDLE}/modules/"*.ko
echo "KERNEL_BUNDLE_BUILD_COMPLETE"
