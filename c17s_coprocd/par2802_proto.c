/*
 * PixArt PAR2802QN Coprocessor Protocol & Hardware Implementation
 * SPDX-License-Identifier: GPL-2.0-only
 */

#define _GNU_SOURCE
#include "par2802_proto.h"

#include <errno.h>
#include <fcntl.h>
#include <linux/gpio.h>
#include <linux/i2c-dev.h>
#include <linux/i2c.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <termios.h>
#include <time.h>
#include <unistd.h>

static uint16_t g_crc_table[256];
static bool g_crc_inited = false;

static void init_crc_table(void) {
    if (g_crc_inited) return;
    for (int i = 0; i < 256; i++) {
        uint16_t c = (uint16_t)(i << 8);
        for (int b = 0; b < 8; b++) {
            c = (c & 0x8000u) ? (uint16_t)((c << 1) ^ 0x1021u) : (uint16_t)(c << 1);
        }
        g_crc_table[i] = c;
    }
    g_crc_inited = true;
}

uint16_t par2802_crc16(const uint8_t *data, size_t len) {
    init_crc_table();
    uint16_t crc = 0xFFFFu;
    for (size_t i = 0; i < len; i++) {
        crc = (uint16_t)((crc >> 8) ^ g_crc_table[(crc ^ data[i]) & 0xFFu]);
    }
    return crc;
}

int par2802_uart_encode_frame(uint8_t dir, uint8_t cmd,
                              const uint8_t *payload, size_t payload_len,
                              uint8_t *out_buf, size_t out_cap) {
    size_t n = 1 + payload_len;
    size_t total = n + 7;
    if (!out_buf || out_cap < total || n > 0xFFFFu) return -EINVAL;

    out_buf[0] = 0x00;
    out_buf[1] = 0xFF;
    out_buf[2] = dir;
    out_buf[3] = (uint8_t)((n >> 8) & 0xFFu);
    out_buf[4] = (uint8_t)(n & 0xFFu);
    out_buf[5] = cmd;
    if (payload && payload_len > 0) {
        memcpy(&out_buf[6], payload, payload_len);
    }
    uint16_t crc = par2802_crc16(&out_buf[5], n);
    out_buf[5 + n] = (uint8_t)((crc >> 8) & 0xFFu);
    out_buf[6 + n] = (uint8_t)(crc & 0xFFu);
    return (int)total;
}

int par2802_uart_decode_frame(const uint8_t *frame, size_t frame_len,
                              uint8_t *out_dir, uint8_t *out_cmd,
                              uint8_t *out_payload, size_t *io_payload_len) {
    if (!frame || frame_len < 8) return -EINVAL;
    if (frame[0] != 0x00 || frame[1] != 0xFF) return -EBADMSG;

    uint16_t n = (uint16_t)(((uint16_t)frame[3] << 8) | frame[4]);
    if (n < 1 || (size_t)n + 7 > frame_len) return -EMSGSIZE;

    uint16_t rx_crc = (uint16_t)(((uint16_t)frame[5 + n] << 8) | frame[6 + n]);
    uint16_t calc_crc = par2802_crc16(&frame[5], n);
    if (rx_crc != calc_crc) return -EBADMSG;

    if (out_dir) *out_dir = frame[2];
    if (out_cmd) *out_cmd = frame[5];

    size_t plen = (size_t)n - 1;
    if (io_payload_len) {
        if (out_payload && *io_payload_len < plen) return -ENOBUFS;
        if (out_payload && plen > 0) memcpy(out_payload, &frame[6], plen);
        *io_payload_len = plen;
    }
    return 0;
}

int par2802_power_sysfs(const char *cmd) {
    int fd = open(PAR2802_PWR_SYSFS, O_WRONLY);
    if (fd < 0) return -errno;
    ssize_t w = write(fd, cmd, strlen(cmd));
    int saved = errno;
    close(fd);
    return (w < 0) ? -saved : 0;
}

int par2802_init(par2802_ctx_t *ctx) {
    memset(ctx, 0, sizeof(*ctx));
    ctx->i2c_fd = -1;
    ctx->gpio_out_fd = -1;
    ctx->irq_wake_fd = -1;
    ctx->irq_event_fd = -1;
    ctx->uart_fd = -1;
    pthread_mutex_init(&ctx->lock, NULL);

    ctx->i2c_fd = open(PAR2802_I2C_DEV, O_RDWR);
    if (ctx->i2c_fd < 0) {
        return -errno;
    }

    int chip_fd = open(PAR2802_GPIOCHIP_DEV, O_RDWR);
    if (chip_fd < 0) {
        int err = -errno;
        close(ctx->i2c_fd);
        ctx->i2c_fd = -1;
        return err;
    }

    /* Request GPIO 10 (VDD18, default 0) and GPIO 4 (WAKE active-LOW, default 1 = sleep) */
    struct gpiohandle_request hreq;
    memset(&hreq, 0, sizeof(hreq));
    hreq.lineoffsets[0] = PAR2802_GPIO_VDD18;
    hreq.lineoffsets[1] = PAR2802_GPIO_WAKE;
    hreq.default_values[0] = 0;
    hreq.default_values[1] = 1;
    hreq.flags = GPIOHANDLE_REQUEST_OUTPUT;
    hreq.lines = 2;
    strncpy(hreq.consumer_label, "c17s_coprocd", sizeof(hreq.consumer_label) - 1);

    if (ioctl(chip_fd, GPIO_GET_LINEHANDLE_IOCTL, &hreq) < 0) {
        int err = -errno;
        close(chip_fd);
        close(ctx->i2c_fd);
        ctx->i2c_fd = -1;
        return err;
    }
    ctx->gpio_out_fd = hreq.fd;

    /* Request rising-edge IRQ lines GPIO 8 (wake) and GPIO 6 (non-wake) */
    struct gpioevent_request ereq;
    memset(&ereq, 0, sizeof(ereq));
    ereq.lineoffset = PAR2802_GPIO_IRQ_WAKE;
    ereq.handleflags = GPIOHANDLE_REQUEST_INPUT;
    ereq.eventflags = GPIOEVENT_REQUEST_RISING_EDGE;
    strncpy(ereq.consumer_label, "c17s_coproc_irq8", sizeof(ereq.consumer_label) - 1);
    if (ioctl(chip_fd, GPIO_GET_LINEEVENT_IOCTL, &ereq) == 0) {
        ctx->irq_wake_fd = ereq.fd;
    }

    memset(&ereq, 0, sizeof(ereq));
    ereq.lineoffset = PAR2802_GPIO_IRQ_EVENT;
    ereq.handleflags = GPIOHANDLE_REQUEST_INPUT;
    ereq.eventflags = GPIOEVENT_REQUEST_RISING_EDGE;
    strncpy(ereq.consumer_label, "c17s_coproc_irq6", sizeof(ereq.consumer_label) - 1);
    if (ioctl(chip_fd, GPIO_GET_LINEEVENT_IOCTL, &ereq) == 0) {
        ctx->irq_event_fd = ereq.fd;
    }

    close(chip_fd);
    return 0;
}

void par2802_close(par2802_ctx_t *ctx) {
    if (!ctx) return;
    if (ctx->uart_fd >= 0) close(ctx->uart_fd);
    if (ctx->irq_wake_fd >= 0) close(ctx->irq_wake_fd);
    if (ctx->irq_event_fd >= 0) close(ctx->irq_event_fd);
    if (ctx->gpio_out_fd >= 0) close(ctx->gpio_out_fd);
    if (ctx->i2c_fd >= 0) close(ctx->i2c_fd);
    ctx->uart_fd = ctx->irq_wake_fd = ctx->irq_event_fd = ctx->gpio_out_fd = ctx->i2c_fd = -1;
    pthread_mutex_destroy(&ctx->lock);
}

int par2802_set_gpios(par2802_ctx_t *ctx, uint8_t vdd18_val, uint8_t wake_val) {
    if (ctx->gpio_out_fd < 0) return -ENODEV;
    struct gpiohandle_data data;
    memset(&data, 0, sizeof(data));
    data.values[0] = vdd18_val ? 1 : 0;
    data.values[1] = wake_val ? 1 : 0;
    if (ioctl(ctx->gpio_out_fd, GPIOHANDLE_SET_LINE_VALUES_IOCTL, &data) < 0) {
        return -errno;
    }
    return 0;
}

static int raw_i2c_read(int fd, uint8_t reg, uint8_t *buf, size_t len) {
    struct i2c_msg msgs[2];
    struct i2c_rdwr_ioctl_data rdwr;
    msgs[0].addr = PAR2802_I2C_ADDR;
    msgs[0].flags = 0;
    msgs[0].len = 1;
    msgs[0].buf = &reg;

    msgs[1].addr = PAR2802_I2C_ADDR;
    msgs[1].flags = I2C_M_RD;
    msgs[1].len = (uint16_t)len;
    msgs[1].buf = buf;

    rdwr.msgs = msgs;
    rdwr.nmsgs = 2;
    return (ioctl(fd, I2C_RDWR, &rdwr) < 0) ? -errno : 0;
}

static int raw_i2c_write(int fd, uint8_t reg, const uint8_t *buf, size_t len) {
    uint8_t tmp[256];
    if (len + 1 > sizeof(tmp)) return -EINVAL;
    tmp[0] = reg;
    if (len > 0) memcpy(&tmp[1], buf, len);

    struct i2c_msg msg;
    struct i2c_rdwr_ioctl_data rdwr;
    msg.addr = PAR2802_I2C_ADDR;
    msg.flags = 0;
    msg.len = (uint16_t)(len + 1);
    msg.buf = tmp;

    rdwr.msgs = &msg;
    rdwr.nmsgs = 1;
    return (ioctl(fd, I2C_RDWR, &rdwr) < 0) ? -errno : 0;
}

static int coproc_xfer_locked(par2802_ctx_t *ctx, uint8_t reg,
                              uint8_t *buf, size_t len, bool is_write, bool keep_awake) {
    if (ctx->i2c_fd < 0 || ctx->gpio_out_fd < 0) return -ENODEV;

    /* Drive VDD18=1, WAKE=0 (active-LOW wake) */
    int rc = par2802_set_gpios(ctx, 1, 0);
    if (rc < 0) return rc;
    usleep(3000); /* 3 ms wake settle */

    rc = -EIO;
    for (int retry = 0; retry < 3; retry++) {
        rc = is_write ? raw_i2c_write(ctx->i2c_fd, reg, buf, len)
                      : raw_i2c_read(ctx->i2c_fd, reg, buf, len);
        if (rc == 0) break;
        usleep(2000);
    }

    ctx->keep_awake = keep_awake;
    if (!keep_awake) {
        par2802_set_gpios(ctx, 1, 1); /* Return MCU to deep sleep */
    }
    return rc;
}

int par2802_read_reg(par2802_ctx_t *ctx, uint8_t reg, uint8_t *buf, size_t len, bool keep_awake) {
    pthread_mutex_lock(&ctx->lock);
    int rc = coproc_xfer_locked(ctx, reg, buf, len, false, keep_awake);
    pthread_mutex_unlock(&ctx->lock);
    return rc;
}

int par2802_write_reg(par2802_ctx_t *ctx, uint8_t reg, const uint8_t *buf, size_t len, bool keep_awake) {
    pthread_mutex_lock(&ctx->lock);
    int rc = coproc_xfer_locked(ctx, reg, (uint8_t *)buf, len, true, keep_awake);
    pthread_mutex_unlock(&ctx->lock);
    return rc;
}

int par2802_cold_boot(par2802_ctx_t *ctx, uint16_t *out_fw_ver) {
    /* 1. Ensure GPIO 4 = HIGH (sleep), GPIO 10 = LOW before rail cycle */
    par2802_set_gpios(ctx, 0, 1);

    /* 2. Power-cycle 3.3V ldo_vmch via clean kernel bridge if present */
    int prc = par2802_power_sysfs("cycle");
    if (prc < 0 && prc != -ENOENT) {
        return prc;
    }

    /* 3. Drive GPIO 10 = HIGH (enable VDD18), keep GPIO 4 = HIGH */
    int rc = par2802_set_gpios(ctx, 1, 1);
    if (rc < 0) return rc;

    /* 4. Wait 45 ms for PAR2802QN Cortex-M0 Reset_Handler -> app_twis_confing */
    usleep(45000);

    /* 5. Verify handshake reg[0x01..0x03] == [fw_lo, fw_hi, 0x70] */
    uint8_t hdr[3] = {0};
    rc = par2802_read_reg(ctx, REG_FW_VERSION, hdr, 3, false);
    if (rc < 0) return rc;
    if (hdr[2] != PAR2802_CHIP_MAGIC) return -ENODEV;

    if (out_fw_ver) {
        *out_fw_ver = (uint16_t)(hdr[0] | ((uint16_t)hdr[1] << 8));
    }

    /* 6. Clear stale boot IRQs */
    uint8_t zeros[4] = {0, 0, 0, 0};
    par2802_write_reg(ctx, REG_INT_STATUS, zeros, 4, false);

    /* 7. Snapshot initial config registers */
    if (par2802_read_reg(ctx, REG_CONFIG, ctx->cached_cfg, 4, false) == 0) {
        ctx->has_cached_cfg = true;
    }
    return 0;
}

int par2802_read_clear_irqs(par2802_ctx_t *ctx, uint8_t int_status[4]) {
    int rc = par2802_read_reg(ctx, REG_INT_STATUS, int_status, 4, false);
    if (rc < 0) return rc;
    uint8_t zeros[4] = {0, 0, 0, 0};
    par2802_write_reg(ctx, REG_INT_STATUS, zeros, 4, false);
    return 0;
}

int par2802_set_config_bit(par2802_ctx_t *ctx, int cfg_idx, uint8_t mask, bool enable) {
    if (cfg_idx < 0 || cfg_idx > 3) return -EINVAL;
    uint8_t cfg[4] = {0};
    int rc = par2802_read_reg(ctx, REG_CONFIG, cfg, 4, false);
    if (rc < 0) return rc;

    if (enable) cfg[cfg_idx] |= mask;
    else        cfg[cfg_idx] &= (uint8_t)(~mask);

    bool hold_awake = (cfg[2] & CFG2_UART1_EN) != 0;
    rc = par2802_write_reg(ctx, REG_CONFIG, cfg, 4, hold_awake);
    if (rc == 0) {
        memcpy(ctx->cached_cfg, cfg, 4);
        ctx->has_cached_cfg = true;
    }
    return rc;
}

int par2802_sync_rtc_now(par2802_ctx_t *ctx) {
    time_t now = time(NULL);
    struct tm lt;
    localtime_r(&now, &lt);
    uint8_t rtc[6] = {
        (uint8_t)((lt.tm_year + 1900) % 100),
        (uint8_t)(lt.tm_mon + 1),
        (uint8_t)lt.tm_mday,
        (uint8_t)lt.tm_hour,
        (uint8_t)lt.tm_min,
        (uint8_t)lt.tm_sec,
    };
    return par2802_write_reg(ctx, REG_RTC_TIME, rtc, 6, ctx->keep_awake);
}

int par2802_set_ble_mac(par2802_ctx_t *ctx, const uint8_t mac[6]) {
    return par2802_write_reg(ctx, REG_BLE_MAC_ADDR, mac, 6, ctx->keep_awake);
}

int par2802_send_ble_remote(par2802_ctx_t *ctx, uint8_t code) {
    return par2802_write_reg(ctx, REG_PHONE_REMOTE_CTRL, &code, 1, ctx->keep_awake);
}

int par2802_enter_ota_bootloader(par2802_ctx_t *ctx) {
    uint8_t c1 = 0x01, c2 = 0x06;
    int rc = par2802_write_reg(ctx, REG_BOOT_USER_CMD, &c1, 1, true);
    if (rc < 0) return rc;
    usleep(10000);
    return par2802_write_reg(ctx, REG_BOOT_USER_CMD, &c2, 1, true);
}

static uint32_t read_u32_le(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static int16_t read_i16_le(const uint8_t *p) {
    return (int16_t)((uint16_t)p[0] | ((uint16_t)p[1] << 8));
}

int par2802_read_telemetry(par2802_ctx_t *ctx, par2802_telemetry_t *out) {
    memset(out, 0, sizeof(*out));
    uint8_t id_mac[9] = {0};
    int rc = par2802_read_reg(ctx, REG_FW_VERSION, id_mac, 9, false);
    if (rc < 0) return rc;

    out->fw_version = (uint16_t)(id_mac[0] | ((uint16_t)id_mac[1] << 8));
    out->chip_id = id_mac[2];
    if (out->chip_id != PAR2802_CHIP_MAGIC) return -ENODEV;
    memcpy(out->ble_mac, &id_mac[3], 6);

    uint8_t status_cfg[5] = {0};
    if (par2802_read_reg(ctx, REG_SYS_STATUS, status_cfg, 5, false) == 0) {
        out->ble_connected = (status_cfg[0] & 0x20u) != 0;
        memcpy(out->config, &status_cfg[1], 4);
    }

    uint8_t health[11] = {0}; /* 0x1D .. 0x27 */
    if (par2802_read_reg(ctx, REG_LIVE_HR_BPM, health, 11, false) == 0) {
        out->live_hr_bpm = health[0];
        out->wear_status = health[1];
        out->last_hr_bpm = health[2];
        out->live_spo2_pct = health[5];
        out->last_spo2_pct = health[6];
        out->bp_systolic = health[9];
        out->bp_diastolic = health[10];
    }

    uint8_t motion[18] = {0}; /* 0x34 .. 0x45 */
    if (par2802_read_reg(ctx, REG_STEP_SUMMARY, motion, 18, false) == 0) {
        out->steps = read_u32_le(&motion[0]);
        out->distance = read_u32_le(&motion[4]);
        out->calories = read_u32_le(&motion[8]);
        out->accel_x = read_i16_le(&motion[12]);
        out->accel_y = read_i16_le(&motion[14]);
        out->accel_z = read_i16_le(&motion[16]);
    }

    par2802_read_reg(ctx, REG_SYS_MODE, &out->sys_mode, 1, false);
    out->hardware_ready = true;
    return 0;
}

static speed_t baud_to_speed(uint32_t baud) {
    switch (baud) {
        case 57600:  return B57600;
        case 921600: return B921600;
        case 115200:
        default:     return B115200;
    }
}

int par2802_uart_transact(par2802_ctx_t *ctx, uint32_t baud,
                          uint8_t dir, uint8_t cmd,
                          const uint8_t *tx_payload, size_t tx_len,
                          uint8_t *rx_buf, size_t rx_cap, int timeout_ms) {
    uint8_t frame[512];
    int flen = par2802_uart_encode_frame(dir, cmd, tx_payload, tx_len, frame, sizeof(frame));
    if (flen < 0) return flen;

    /* 1. Enable UART1 via CONFIG[2] bit 3 while holding GPIO 4 LOW */
    int rc = par2802_set_config_bit(ctx, 2, CFG2_UART1_EN, true);
    if (rc < 0) return rc;
    usleep(10000);

    int ufd = open(PAR2802_UART_DEV, O_RDWR | O_NOCTTY | O_NONBLOCK);
    if (ufd < 0) {
        int err = -errno;
        par2802_set_config_bit(ctx, 2, CFG2_UART1_EN, false);
        return err;
    }

    struct termios tio;
    memset(&tio, 0, sizeof(tio));
    tcgetattr(ufd, &tio);
    cfmakeraw(&tio);
    speed_t sp = baud_to_speed(baud);
    cfsetispeed(&tio, sp);
    cfsetospeed(&tio, sp);
    tio.c_cflag |= (CLOCAL | CREAD | CS8);
    tio.c_cflag &= ~(PARENB | CSTOPB | CRTSCTS);
    tcflush(ufd, TCIOFLUSH);
    tcsetattr(ufd, TCSANOW, &tio);

    ssize_t w = write(ufd, frame, (size_t)flen);
    if (w < 0) {
        int err = -errno;
        close(ufd);
        par2802_set_config_bit(ctx, 2, CFG2_UART1_EN, false);
        return err;
    }

    size_t got = 0;
    struct pollfd pfd = { .fd = ufd, .events = POLLIN };
    while (got < rx_cap) {
        int pr = poll(&pfd, 1, timeout_ms);
        if (pr <= 0) break;
        ssize_t r = read(ufd, rx_buf + got, rx_cap - got);
        if (r <= 0) break;
        got += (size_t)r;
        timeout_ms = 50; /* short inter-byte tail once stream starts */
    }

    close(ufd);
    /* 2. Disable UART1 and release GPIO 4 HIGH to resume deep sleep */
    par2802_set_config_bit(ctx, 2, CFG2_UART1_EN, false);
    return (int)got;
}

int par2802_protocol_selftest(void) {
    /* Verify hybrid CRC-16 determinism and frame round-trip */
    const uint8_t sample_payload[] = { 0x11, 0x22, 0x33, 0x44 };
    uint8_t wire[64];
    int n = par2802_uart_encode_frame(0x01, 0xA5, sample_payload, sizeof(sample_payload), wire, sizeof(wire));
    if (n != 12) return -1;
    if (wire[0] != 0x00 || wire[1] != 0xFF || wire[2] != 0x01 || wire[3] != 0x00 || wire[4] != 0x05 || wire[5] != 0xA5)
        return -2;

    uint8_t dir = 0, cmd = 0, dec[16];
    size_t dec_len = sizeof(dec);
    if (par2802_uart_decode_frame(wire, (size_t)n, &dir, &cmd, dec, &dec_len) != 0) return -3;
    if (dir != 0x01 || cmd != 0xA5 || dec_len != 4 || memcmp(dec, sample_payload, 4) != 0) return -4;

    /* Flip a bit and verify CRC rejection */
    wire[7] ^= 0x01;
    dec_len = sizeof(dec);
    if (par2802_uart_decode_frame(wire, (size_t)n, &dir, &cmd, dec, &dec_len) == 0) return -5;

    return 0;
}
