/*
 * PixArt PAR2802QN Coprocessor Protocol & Hardware Interface
 * Target: LOKMAT APPLLP 5 MAX (C17S) — Project Daily DrivrR
 * SPDX-License-Identifier: GPL-2.0-only
 */

#ifndef PAR2802_PROTO_H
#define PAR2802_PROTO_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <pthread.h>

#define PAR2802_I2C_DEV         "/dev/i2c-4"
#define PAR2802_I2C_ADDR_DEF    0x60 /* Factory wiite_corp_i2c_probe forces client->addr=0xe0 -> (0xe0<<1)&0xff=0xc0 == 0x60<<1 */
#define PAR2802_UART_DEV        "/dev/ttyS1"
#define PAR2802_GPIOCHIP_DEV    "/dev/gpiochip0"
#define PAR2802_PWR_SYSFS       "/sys/devices/platform/c17s_coproc_pwr/power_on"
#define PAR2802_PINCTRL_SYSFS   "/sys/devices/platform/c17s_coproc_pwr/pinctrl_mode"

#define PAR2802_GPIO_VDD18      10  /* Active-HIGH: 1 = VDD18 ON */
#define PAR2802_GPIO_WAKE       4   /* Active-LOW:  0 = AWAKE, 1 = DEEP SLEEP */
#define PAR2802_GPIO_IRQ_WAKE   8   /* MCU -> Host wake IRQ */
#define PAR2802_GPIO_IRQ_EVENT  6   /* MCU -> Host non-wake IRQ */

#define PAR2802_CHIP_MAGIC      0x70 /* 'p' */

/* I2C4 192-byte register map (app_twis_register_t) */
#define REG_BOOT_USER_CMD       0x00
#define REG_FW_VERSION          0x01 /* 2 B LE */
#define REG_CHIP_ID             0x03 /* 0x70 */
#define REG_BLE_MAC_ADDR        0x04 /* 6 B */
#define REG_TEST0_CMD           0x0A
#define REG_INT_STATUS          0x0E /* 4 B: 0x0E..0x11 */
#define REG_SYS_STATUS          0x12
#define REG_CONFIG              0x13 /* 4 B: 0x13..0x16 */
#define REG_RTC_TIME            0x17 /* 6 B: YY MM DD hh mm ss */
#define REG_LIVE_HR_BPM         0x1D
#define REG_PPG_WEAR_STATUS     0x1E /* 2 = off-wrist, 4 = on-wrist */
#define REG_LAST_HR_BPM         0x1F
#define REG_HR_INTERVAL_CFG     0x21
#define REG_LIVE_SPO2_PCT       0x22
#define REG_LAST_SPO2_PCT       0x23
#define REG_STEP_CFG            0x25
#define REG_BP_SYSTOLIC         0x26
#define REG_BP_DIASTOLIC        0x27
#define REG_ACCEL_ODR           0x31
#define REG_ACCEL_ORIENT        0x32
#define REG_STEP_SUMMARY        0x34 /* 12 B: 3x uint32 LE (steps, dist, cal) */
#define REG_ACCEL_XYZ           0x40 /* 6 B: 3x int16 LE */
#define REG_ALERT_THRESH        0x5D /* 2 B */
#define REG_SPORT_SUMMARY       0x5F /* 17 B */
#define REG_BLE_NAME_BUF        0x70 /* 16 B */
#define REG_SYS_MODE_CMD        0x80
#define REG_SYS_MODE            0x81
#define REG_PHONE_REMOTE_CTRL   0x82
#define REG_USER_PROFILE        0x83 /* 8 B */

/* CONFIG[0] (0x13) */
#define CFG0_HR_EN              (1u << 0)
#define CFG0_SPO2_EN            (1u << 2)
#define CFG0_BARO_EN            (1u << 4)
#define CFG0_HR_CONT_EN         (1u << 7)

/* CONFIG[1] (0x14) */
#define CFG1_STEPS_EN           (1u << 0)
#define CFG1_TILT_WAKE_EN       (1u << 1)
#define CFG1_NOTIF_EN           (1u << 3)
#define CFG1_HRV_EN             (1u << 5)
#define CFG1_SCREEN_OFF_HINT    (1u << 7)

/* CONFIG[2] (0x15) */
#define CFG2_GSENSOR_EN         (1u << 0)
#define CFG2_ACCEL_STREAM_EN    (1u << 2)
#define CFG2_UART1_EN           (1u << 3)
#define CFG2_FACTORY_RESET      (1u << 7)

/* CONFIG[3] (0x16) */
#define CFG3_TIME_24H           (1u << 0)
#define CFG3_TWIM_RESET         (1u << 1)
#define CFG3_METRIC             (1u << 2)
#define CFG3_CELSIUS            (1u << 3)

typedef struct {
    bool hardware_ready;
    uint8_t chip_id;
    uint16_t fw_version;
    uint8_t ble_mac[6];
    bool ble_connected;
    uint8_t config[4];
    uint8_t live_hr_bpm;
    uint8_t last_hr_bpm;
    uint8_t wear_status; /* 2 = off-wrist, 4 = on-wrist */
    uint8_t live_spo2_pct;
    uint8_t last_spo2_pct;
    uint8_t bp_systolic;
    uint8_t bp_diastolic;
    uint32_t steps;
    uint32_t distance;
    uint32_t calories;
    int16_t accel_x;
    int16_t accel_y;
    int16_t accel_z;
    uint8_t sys_mode;
} par2802_telemetry_t;

typedef struct {
    int i2c_fd;
    uint8_t i2c_addr;      /* Active 7-bit I2C4 address (auto-detected) */
    int gpio_out_fd;       /* linehandle for GPIO 10 (idx 0) & GPIO 4 (idx 1) */
    int irq_wake_fd;       /* lineevent fd for GPIO 8 */
    int irq_event_fd;      /* lineevent fd for GPIO 6 */
    int uart_fd;
    bool keep_awake;
    uint8_t cached_cfg[4];
    bool has_cached_cfg;
    pthread_mutex_t lock;
} par2802_ctx_t;

/* Hybrid CRC-16 (MSB-first 0x1021 table + right-shift loop, init 0xFFFF) */
uint16_t par2802_crc16(const uint8_t *data, size_t len);

/* UART1 frame encode / decode */
int par2802_uart_encode_frame(uint8_t dir, uint8_t cmd,
                              const uint8_t *payload, size_t payload_len,
                              uint8_t *out_buf, size_t out_cap);
int par2802_uart_decode_frame(const uint8_t *frame, size_t frame_len,
                              uint8_t *out_dir, uint8_t *out_cmd,
                              uint8_t *out_payload, size_t *io_payload_len);

/* Lifecycle & Power */
int par2802_init(par2802_ctx_t *ctx);
void par2802_close(par2802_ctx_t *ctx);
int par2802_power_sysfs(const char *cmd); /* "1", "0", "cycle" */
int par2802_set_gpios(par2802_ctx_t *ctx, uint8_t vdd18_val, uint8_t wake_val);
int par2802_cold_boot(par2802_ctx_t *ctx, uint16_t *out_fw_ver);

/* Serialized I2C4 wake/sleep register access */
int par2802_read_reg(par2802_ctx_t *ctx, uint8_t reg, uint8_t *buf, size_t len, bool keep_awake);
int par2802_write_reg(par2802_ctx_t *ctx, uint8_t reg, const uint8_t *buf, size_t len, bool keep_awake);

/* High-level hardware operations */
int par2802_read_telemetry(par2802_ctx_t *ctx, par2802_telemetry_t *out);
int par2802_read_clear_irqs(par2802_ctx_t *ctx, uint8_t int_status[4]);
int par2802_set_config_bit(par2802_ctx_t *ctx, int cfg_idx, uint8_t mask, bool enable);
int par2802_sync_rtc_now(par2802_ctx_t *ctx);
int par2802_set_ble_mac(par2802_ctx_t *ctx, const uint8_t mac[6]);
int par2802_send_ble_remote(par2802_ctx_t *ctx, uint8_t code);
int par2802_enter_ota_bootloader(par2802_ctx_t *ctx);

/* UART1 transaction helper (enables CFG2_UART1_EN + holds GPIO 4 LOW) */
int par2802_uart_transact(par2802_ctx_t *ctx, uint32_t baud,
                          uint8_t dir, uint8_t cmd,
                          const uint8_t *tx_payload, size_t tx_len,
                          uint8_t *rx_buf, size_t rx_cap, int timeout_ms);

/* Power-on I2C4 bus scan (0x03..0x77) while holding VDD18=1, WAKE=0 */
int par2802_scan_bus(par2802_ctx_t *ctx, int settle_ms);

/* Self-test for CRC-16 and framing (no hardware needed) */
int par2802_protocol_selftest(void);

#endif /* PAR2802_PROTO_H */
