/*
 * c17s_coproc_cli — PixArt PAR2802QN Hardware Verification & Control CLI
 * SPDX-License-Identifier: GPL-2.0-only
 */

#include "par2802_proto.h"

#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static void print_telemetry_json(const par2802_telemetry_t *t) {
    printf("{\"hardware_ready\":%s,\"chip_id\":\"0x%02x\",\"fw_version\":%u,"
           "\"ble_mac\":\"%02X:%02X:%02X:%02X:%02X:%02X\",\"ble_connected\":%s,"
           "\"config\":[\"0x%02x\",\"0x%02x\",\"0x%02x\",\"0x%02x\"],"
           "\"live_hr_bpm\":%u,\"last_hr_bpm\":%u,\"wear_status\":%u,\"on_wrist\":%s,"
           "\"live_spo2_pct\":%u,\"last_spo2_pct\":%u,"
           "\"bp_systolic\":%u,\"bp_diastolic\":%u,"
           "\"steps\":%u,\"distance\":%u,\"calories\":%u,"
           "\"accel_xyz\":[%d,%d,%d],\"sys_mode\":%u}\n",
           t->hardware_ready ? "true" : "false",
           t->chip_id, t->fw_version,
           t->ble_mac[5], t->ble_mac[4], t->ble_mac[3],
           t->ble_mac[2], t->ble_mac[1], t->ble_mac[0],
           t->ble_connected ? "true" : "false",
           t->config[0], t->config[1], t->config[2], t->config[3],
           t->live_hr_bpm, t->last_hr_bpm, t->wear_status,
           (t->wear_status == 4) ? "true" : "false",
           t->live_spo2_pct, t->last_spo2_pct,
           t->bp_systolic, t->bp_diastolic,
           t->steps, t->distance, t->calories,
           t->accel_x, t->accel_y, t->accel_z,
           t->sys_mode);
}

static int resolve_feature(const char *name, int *cfg_idx, uint8_t *mask) {
    if (strcmp(name, "hr") == 0)          { *cfg_idx = 0; *mask = CFG0_HR_EN; return 0; }
    if (strcmp(name, "hr_cont") == 0)     { *cfg_idx = 0; *mask = CFG0_HR_CONT_EN; return 0; }
    if (strcmp(name, "spo2") == 0)        { *cfg_idx = 0; *mask = CFG0_SPO2_EN; return 0; }
    if (strcmp(name, "steps") == 0)       { *cfg_idx = 1; *mask = CFG1_STEPS_EN; return 0; }
    if (strcmp(name, "tilt") == 0)        { *cfg_idx = 1; *mask = CFG1_TILT_WAKE_EN; return 0; }
    if (strcmp(name, "notif") == 0)       { *cfg_idx = 1; *mask = CFG1_NOTIF_EN; return 0; }
    if (strcmp(name, "hrv") == 0)         { *cfg_idx = 1; *mask = CFG1_HRV_EN; return 0; }
    if (strcmp(name, "gsensor") == 0)     { *cfg_idx = 2; *mask = CFG2_GSENSOR_EN; return 0; }
    if (strcmp(name, "accel") == 0)       { *cfg_idx = 2; *mask = CFG2_ACCEL_STREAM_EN; return 0; }
    if (strcmp(name, "uart") == 0)        { *cfg_idx = 2; *mask = CFG2_UART1_EN; return 0; }
    return -1;
}

static void usage(const char *prog) {
    fprintf(stderr,
        "Usage: %s <command> [args]\n"
        "Commands:\n"
        "  self-test                    Run offline CRC-16 + UART frame codec tests\n"
        "  scan [settle_ms]             Power rail ON and scan /dev/i2c-4 (0x03..0x77)\n"
        "  power <on|off|cycle>         Control MT6357 ldo_vmch via c17s_coproc_pwr\n"
        "  probe                        Cold-boot PAR2802QN, verify 0x70, dump JSON\n"
        "  dump                         Read live HR/SpO2/Wear/Steps/Accel/BLE JSON\n"
        "  enable <hr|hr_cont|spo2|steps|tilt|notif|hrv|gsensor|accel|uart>\n"
        "  disable <feature>            Disable feature bit in CONFIG[0..2]\n"
        "  sync-rtc                     Sync system wall-clock to PAR2802QN RTC\n"
        "  set-mac <AA:BB:CC:DD:EE:FF>  Write custom 6-byte BLE MAC to 0x04..0x09\n"
        "  remote <hex_code>            Send BLE remote control action via 0x82\n"
        "  uart-send <dir> <cmd> [hex]  Send framed CRC-16 UART1 command\n"
        "  enter-ota --confirm-ota      Enter PAR2802QN OTA bootloader (0x00: 01,06)\n",
        prog);
}

int main(int argc, char **argv) {
    if (argc < 2) {
        usage(argv[0]);
        return 1;
    }

    if (strcmp(argv[1], "self-test") == 0) {
        int rc = par2802_protocol_selftest();
        printf("{\"selftest\":\"%s\",\"rc\":%d}\n", rc == 0 ? "PASS" : "FAIL", rc);
        return rc == 0 ? 0 : 1;
    }

    if (strcmp(argv[1], "power") == 0 && argc >= 3) {
        const char *mode = argv[2];
        const char *val = (strcmp(mode, "on") == 0) ? "1" :
                          (strcmp(mode, "off") == 0) ? "0" :
                          (strcmp(mode, "cycle") == 0) ? "cycle" : NULL;
        if (!val) { usage(argv[0]); return 1; }
        int rc = par2802_power_sysfs(val);
        printf("{\"power\":\"%s\",\"rc\":%d,\"err\":\"%s\"}\n",
               mode, rc, rc < 0 ? strerror(-rc) : "ok");
        return rc == 0 ? 0 : 1;
    }

    par2802_ctx_t ctx;
    int rc = par2802_init(&ctx);
    if (rc < 0) {
        fprintf(stderr, "par2802_init failed: %s (%d)\n", strerror(-rc), rc);
        return 1;
    }

    int exit_code = 0;
    if (strcmp(argv[1], "scan") == 0) {
        int ms = (argc >= 3) ? atoi(argv[2]) : 500;
        rc = par2802_scan_bus(&ctx, ms);
        exit_code = (rc == 0) ? 0 : 1;
    } else if (strcmp(argv[1], "probe") == 0) {
        uint16_t fw = 0;
        rc = par2802_cold_boot(&ctx, &fw);
        if (rc < 0) {
            fprintf(stderr, "cold_boot handshake failed: %s (%d)\n", strerror(-rc), rc);
            exit_code = 1;
        } else {
            fprintf(stderr, "[probe] PAR2802QN matched at 7-bit I2C addr 0x%02x (FW=%u)\n", ctx.i2c_addr, fw);
            par2802_telemetry_t t;
            rc = par2802_read_telemetry(&ctx, &t);
            if (rc == 0) print_telemetry_json(&t);
            else { fprintf(stderr, "telemetry read failed: %s\n", strerror(-rc)); exit_code = 1; }
        }
    } else if (strcmp(argv[1], "dump") == 0) {
        par2802_telemetry_t t;
        rc = par2802_read_telemetry(&ctx, &t);
        if (rc == 0) print_telemetry_json(&t);
        else { fprintf(stderr, "dump failed: %s (%d)\n", strerror(-rc), rc); exit_code = 1; }
    } else if ((strcmp(argv[1], "enable") == 0 || strcmp(argv[1], "disable") == 0) && argc >= 3) {
        int idx = 0; uint8_t mask = 0;
        if (resolve_feature(argv[2], &idx, &mask) < 0) {
            fprintf(stderr, "unknown feature: %s\n", argv[2]);
            exit_code = 1;
        } else {
            bool en = (strcmp(argv[1], "enable") == 0);
            rc = par2802_set_config_bit(&ctx, idx, mask, en);
            printf("{\"feature\":\"%s\",\"enabled\":%s,\"rc\":%d}\n", argv[2], en ? "true" : "false", rc);
            if (rc < 0) exit_code = 1;
        }
    } else if (strcmp(argv[1], "sync-rtc") == 0) {
        rc = par2802_sync_rtc_now(&ctx);
        printf("{\"sync_rtc\":%s,\"rc\":%d}\n", rc == 0 ? "true" : "false", rc);
        if (rc < 0) exit_code = 1;
    } else if (strcmp(argv[1], "set-mac") == 0 && argc >= 3) {
        unsigned int b[6];
        if (sscanf(argv[2], "%x:%x:%x:%x:%x:%x", &b[0], &b[1], &b[2], &b[3], &b[4], &b[5]) != 6) {
            fprintf(stderr, "invalid MAC format\n");
            exit_code = 1;
        } else {
            uint8_t mac[6] = { b[5], b[4], b[3], b[2], b[1], b[0] };
            rc = par2802_set_ble_mac(&ctx, mac);
            printf("{\"set_mac\":\"%s\",\"rc\":%d}\n", argv[2], rc);
            if (rc < 0) exit_code = 1;
        }
    } else if (strcmp(argv[1], "remote") == 0 && argc >= 3) {
        uint8_t code = (uint8_t)strtoul(argv[2], NULL, 16);
        rc = par2802_send_ble_remote(&ctx, code);
        printf("{\"remote\":\"0x%02x\",\"rc\":%d}\n", code, rc);
        if (rc < 0) exit_code = 1;
    } else if (strcmp(argv[1], "uart-send") == 0 && argc >= 4) {
        uint8_t dir = (uint8_t)strtoul(argv[2], NULL, 16);
        uint8_t cmd = (uint8_t)strtoul(argv[3], NULL, 16);
        uint8_t payload[256];
        size_t plen = 0;
        if (argc >= 5) {
            const char *hx = argv[4];
            size_t hlen = strlen(hx);
            for (size_t i = 0; i + 1 < hlen && plen < sizeof(payload); i += 2) {
                char tmp[3] = { hx[i], hx[i + 1], '\0' };
                payload[plen++] = (uint8_t)strtoul(tmp, NULL, 16);
            }
        }
        uint8_t rx[512];
        int rxn = par2802_uart_transact(&ctx, 115200, dir, cmd, payload, plen, rx, sizeof(rx), 400);
        printf("{\"uart_rx_bytes\":%d,\"hex\":\"", rxn);
        for (int i = 0; i < rxn; i++) printf("%02x", rx[i]);
        printf("\"}\n");
        if (rxn < 0) exit_code = 1;
    } else if (strcmp(argv[1], "enter-ota") == 0 && argc >= 3 && strcmp(argv[2], "--confirm-ota") == 0) {
        rc = par2802_enter_ota_bootloader(&ctx);
        printf("{\"ota_bootloader\":%s,\"rc\":%d}\n", rc == 0 ? "true" : "false", rc);
        if (rc < 0) exit_code = 1;
    } else {
        usage(argv[0]);
        exit_code = 1;
    }

    par2802_close(&ctx);
    return exit_code;
}
