NDK_BIN ?= /home/beright1976/Downloads/LOKMAT_5_MAX_C17S_RESEARCH_DRIVE/C17S_LOKMAT5MAX_FACTORY_STATE/LOKMAT_C17S_MT6765_aosp10/.ksun_toolchain/android-sdk/ndk/29.0.14206865/toolchains/llvm/prebuilt/linux-x86_64/bin
CC_ARM64 ?= $(NDK_BIN)/aarch64-linux-android29-clang
CC_HOST ?= gcc
CFLAGS := -O2 -Wall -Wextra -std=gnu11 -pthread

OUT_DIR := ../prebuilt/bin

.PHONY: all arm64 host-test clean

all: arm64

arm64:
	@mkdir -p $(OUT_DIR)
	$(CC_ARM64) $(CFLAGS) -o $(OUT_DIR)/c17s_coproc_cli c17s_coproc_cli.c par2802_proto.c
	$(CC_ARM64) $(CFLAGS) -o $(OUT_DIR)/c17s_coprocd c17s_coprocd.c par2802_proto.c
	@file $(OUT_DIR)/c17s_coproc_cli $(OUT_DIR)/c17s_coprocd

host-test:
	$(CC_HOST) $(CFLAGS) -o /tmp/c17s_coproc_cli_host c17s_coproc_cli.c par2802_proto.c
	/tmp/c17s_coproc_cli_host self-test
	@rm -f /tmp/c17s_coproc_cli_host

clean:
	rm -f $(OUT_DIR)/c17s_coproc_cli $(OUT_DIR)/c17s_coprocd
