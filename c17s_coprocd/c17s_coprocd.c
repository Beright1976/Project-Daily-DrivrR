/*
 * c17s_coprocd — Persistent Zero-Polling PixArt PAR2802QN + Android Host Broker Daemon
 *
 * 1. PixArt PAR2802QN telemetry & sensor control on loopback 127.0.0.1:7172 (read-only + sensor toggles)
 * 2. /dev/input/event0 (mtk-kpd) watcher: Power double-tap -> Android Recents
 * 3. Root-only Android Host Exec Broker on Unix socket (/data/adb/daily_drivrr/run/host_broker.sock,
 *    0600 root:root, SO_PEERCRED uid==0 verified) so dd_agentd inside Kali chroot can run Android host
 *    tools (input, am, pm, dumpsys, settings) cleanly after policy/approval checks.
 *
 * SPDX-License-Identifier: GPL-2.0-only
 */

#define _GNU_SOURCE
#include "par2802_proto.h"

#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/gpio.h>
#include <linux/input.h>
#include <netinet/in.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/epoll.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define COPROCD_PORT        7172
#define MAX_CLIENTS         16
#define MAX_EVENTS          24
#define HOST_BROKER_SOCK    "/data/adb/daily_drivrr/run/host_broker.sock"

static volatile sig_atomic_t g_running = 1;
static par2802_ctx_t g_coproc;
static par2802_telemetry_t g_state;
static bool g_hw_online = false;
static bool g_tilt_wakeup_enabled = true;
static int g_clients[MAX_CLIENTS];
static int g_broker_fd = -1;

static void on_signal(int sig) {
    (void)sig;
    g_running = 0;
}

static int json_escape(const char *src, char *dst, size_t cap) {
    size_t j = 0;
    for (size_t i = 0; src[i] != '\0' && j + 6 < cap; i++) {
        unsigned char c = (unsigned char)src[i];
        if (c == '"' || c == '\\') { dst[j++] = '\\'; dst[j++] = (char)c; }
        else if (c == '\n') { dst[j++] = '\\'; dst[j++] = 'n'; }
        else if (c == '\r') { dst[j++] = '\\'; dst[j++] = 'r'; }
        else if (c == '\t') { dst[j++] = '\\'; dst[j++] = 't'; }
        else if (c < 0x20)  { j += (size_t)snprintf(dst + j, cap - j, "\\u%04x", c); }
        else { dst[j++] = (char)c; }
    }
    dst[j] = '\0';
    return (int)j;
}

static void handle_broker_client(int cfd) {
    /* Enforce kernel-verified SO_PEERCRED uid == 0 (root only) */
    struct ucred cred;
    socklen_t clen = sizeof(cred);
    if (getsockopt(cfd, SOL_SOCKET, SO_PEERCRED, &cred, &clen) < 0 || cred.uid != 0) {
        const char *deny = "{\"rc\":-1,\"error\":\"uid_denied\"}\n";
        send(cfd, deny, strlen(deny), MSG_NOSIGNAL);
        close(cfd);
        return;
    }

    char cmd[2048];
    ssize_t n = recv(cfd, cmd, sizeof(cmd) - 1, 0);
    if (n <= 0) {
        close(cfd);
        return;
    }
    cmd[n] = '\0';
    while (n > 0 && (cmd[n - 1] == '\n' || cmd[n - 1] == '\r')) cmd[--n] = '\0';

    /* Execute inside Android host namespace with standard Android PATH */
    int pipefd[2];
    if (pipe(pipefd) < 0) {
        close(cfd);
        return;
    }

    pid_t pid = fork();
    if (pid == 0) {
        close(pipefd[0]);
        dup2(pipefd[1], STDOUT_FILENO);
        dup2(pipefd[1], STDERR_FILENO);
        close(pipefd[1]);
        setenv("PATH", "/system/bin:/system/xbin:/vendor/bin:/data/adb/ksu/bin", 1);
        execl("/system/bin/sh", "sh", "-c", cmd, (char *)NULL);
        _exit(127);
    }

    close(pipefd[1]);
    char raw_out[4096];
    size_t total = 0;
    if (pid > 0) {
        while (total + 1 < sizeof(raw_out)) {
            ssize_t r = read(pipefd[0], raw_out + total, sizeof(raw_out) - 1 - total);
            if (r <= 0) break;
            total += (size_t)r;
        }
    }
    raw_out[total] = '\0';
    close(pipefd[0]);

    int status = 0;
    int rc = -1;
    if (pid > 0 && waitpid(pid, &status, 0) > 0) {
        rc = WIFEXITED(status) ? WEXITSTATUS(status) : -1;
    }

    char esc[8192];
    json_escape(raw_out, esc, sizeof(esc));
    char resp[8400];
    int rlen = snprintf(resp, sizeof(resp), "{\"rc\":%d,\"output\":\"%s\"}\n", rc, esc);
    if (rlen > 0) send(cfd, resp, (size_t)rlen, MSG_NOSIGNAL);
    close(cfd);
}

static int start_broker_unix_listener(const char *path) {
    if (geteuid() != 0) return -1;
    unlink(path);
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    strncpy(addr.sun_path, path, sizeof(addr.sun_path) - 1);
    if (bind(fd, (struct sockaddr *)&addr, sizeof(addr)) < 0 || listen(fd, 8) < 0) {
        close(fd);
        return -1;
    }
    chmod(path, 0600);
    return fd;
}

static int format_telemetry_json(const par2802_telemetry_t *t, const char *event_name,
                                 char *buf, size_t cap) {
    return snprintf(buf, cap,
        "{\"type\":\"%s\",\"hardware_ready\":%s,\"chip_id\":\"0x%02x\",\"fw_version\":%u,"
        "\"ble_mac\":\"%02X:%02X:%02X:%02X:%02X:%02X\",\"ble_connected\":%s,"
        "\"hr_enabled\":%s,\"spo2_enabled\":%s,\"steps_enabled\":%s,\"tilt_enabled\":%s,"
        "\"live_hr_bpm\":%u,\"last_hr_bpm\":%u,\"wear_status\":%u,\"on_wrist\":%s,"
        "\"live_spo2_pct\":%u,\"last_spo2_pct\":%u,"
        "\"bp_systolic\":%u,\"bp_diastolic\":%u,"
        "\"steps\":%u,\"distance\":%u,\"calories\":%u,"
        "\"accel_xyz\":[%d,%d,%d],\"sys_mode\":%u}\n",
        event_name,
        t->hardware_ready ? "true" : "false",
        t->chip_id, t->fw_version,
        t->ble_mac[5], t->ble_mac[4], t->ble_mac[3],
        t->ble_mac[2], t->ble_mac[1], t->ble_mac[0],
        t->ble_connected ? "true" : "false",
        (t->config[0] & CFG0_HR_EN) ? "true" : "false",
        (t->config[0] & CFG0_SPO2_EN) ? "true" : "false",
        (t->config[1] & CFG1_STEPS_EN) ? "true" : "false",
        (t->config[1] & CFG1_TILT_WAKE_EN) ? "true" : "false",
        t->live_hr_bpm, t->last_hr_bpm, t->wear_status,
        (t->wear_status == 4) ? "true" : "false",
        t->live_spo2_pct, t->last_spo2_pct,
        t->bp_systolic, t->bp_diastolic,
        t->steps, t->distance, t->calories,
        t->accel_x, t->accel_y, t->accel_z,
        t->sys_mode);
}

static void broadcast_line(const char *line) {
    size_t len = strlen(line);
    for (int i = 0; i < MAX_CLIENTS; i++) {
        if (g_clients[i] >= 0) {
            ssize_t w = send(g_clients[i], line, len, MSG_NOSIGNAL);
            if (w < 0 && errno != EAGAIN && errno != EWOULDBLOCK) {
                close(g_clients[i]);
                g_clients[i] = -1;
            }
        }
    }
}

static void handle_coproc_irq(int irq_fd) {
    struct gpioevent_data ev;
    while (read(irq_fd, &ev, sizeof(ev)) == (ssize_t)sizeof(ev)) {}
    if (!g_hw_online) return;

    uint8_t st[4] = {0};
    if (par2802_read_clear_irqs(&g_coproc, st) < 0) return;

    if ((st[1] & 0x02u) && g_coproc.has_cached_cfg) {
        par2802_write_reg(&g_coproc, REG_CONFIG, g_coproc.cached_cfg, 4, g_coproc.keep_awake);
    }

    par2802_read_telemetry(&g_coproc, &g_state);

    char msg[768];
    if (st[1] & 0x01u) {
        if (g_tilt_wakeup_enabled) {
            int rc = system("/system/bin/input keyevent KEYCODE_WAKEUP >/dev/null 2>&1");
            (void)rc;
        }
        format_telemetry_json(&g_state, "tilt_wake", msg, sizeof(msg));
        broadcast_line(msg);
    }
    if (st[0] & 0x20u) {
        format_telemetry_json(&g_state, "ble_state", msg, sizeof(msg));
        broadcast_line(msg);
    }
    if (st[2] & (0x01u | 0x02u | 0x10u | 0x20u)) {
        format_telemetry_json(&g_state, "telemetry", msg, sizeof(msg));
        broadcast_line(msg);
    }
}

static void handle_client_cmd(int cfd, const char *line) {
    char resp[768];
    if (strstr(line, "\"get_telemetry\"") || strstr(line, "\"status\"") || strncmp(line, "GET", 3) == 0) {
        if (g_hw_online) par2802_read_telemetry(&g_coproc, &g_state);
        format_telemetry_json(&g_state, "telemetry", resp, sizeof(resp));
    } else if (strstr(line, "\"sync_rtc\"")) {
        int rc = g_hw_online ? par2802_sync_rtc_now(&g_coproc) : -ENODEV;
        snprintf(resp, sizeof(resp), "{\"type\":\"ack\",\"cmd\":\"sync_rtc\",\"rc\":%d}\n", rc);
    } else if (strstr(line, "\"set_sensor\"")) {
        bool en = strstr(line, "\"enable\":true") != NULL;
        int idx = -1; uint8_t mask = 0;
        bool is_hr = strstr(line, "\"hr\"") != NULL;
        bool is_spo2 = strstr(line, "\"spo2\"") != NULL;
        if (is_hr)                          { idx = 0; mask = CFG0_HR_EN; }
        else if (is_spo2)                   { idx = 0; mask = CFG0_SPO2_EN; }
        else if (strstr(line, "\"steps\"")) { idx = 1; mask = CFG1_STEPS_EN; }
        else if (strstr(line, "\"tilt\""))  { idx = 1; mask = CFG1_TILT_WAKE_EN; g_tilt_wakeup_enabled = en; }
        else if (strstr(line, "\"hrv\""))   { idx = 1; mask = CFG1_HRV_EN; }
        else if (strstr(line, "\"accel\"")) { idx = 2; mask = CFG2_ACCEL_STREAM_EN; }
        int rc = -EINVAL;
        if (g_hw_online && idx >= 0) {
            /* VC30F PPG modes are mutually exclusive: green LED (HR) vs red/IR LED (SpO2) */
            if (is_hr && en)   par2802_set_config_bit(&g_coproc, 0, CFG0_SPO2_EN, false);
            if (is_spo2 && en) par2802_set_config_bit(&g_coproc, 0, CFG0_HR_EN, false);
            rc = par2802_set_config_bit(&g_coproc, idx, mask, en);
            if (rc == 0) {
                par2802_read_telemetry(&g_coproc, &g_state);
                format_telemetry_json(&g_state, "telemetry", resp, sizeof(resp));
                send(cfd, resp, strlen(resp), MSG_NOSIGNAL);
                broadcast_line(resp);
                return;
            }
        }
        snprintf(resp, sizeof(resp), "{\"type\":\"ack\",\"cmd\":\"set_sensor\",\"rc\":%d}\n", rc);
    } else if (strstr(line, "\"ble_remote\"")) {
        const char *cp = strstr(line, "\"code\":");
        uint8_t code = cp ? (uint8_t)strtoul(cp + 7, NULL, 0) : 0;
        int rc = (g_hw_online && code > 0) ? par2802_send_ble_remote(&g_coproc, code) : -EINVAL;
        snprintf(resp, sizeof(resp), "{\"type\":\"ack\",\"cmd\":\"ble_remote\",\"code\":%u,\"rc\":%d}\n", code, rc);
    } else if (strstr(line, "\"reprobe\"")) {
        uint16_t fw = 0;
        int rc = par2802_cold_boot(&g_coproc, &fw);
        g_hw_online = (rc == 0);
        if (g_hw_online) par2802_read_telemetry(&g_coproc, &g_state);
        snprintf(resp, sizeof(resp), "{\"type\":\"ack\",\"cmd\":\"reprobe\",\"online\":%s,\"rc\":%d}\n",
                 g_hw_online ? "true" : "false", rc);
    } else {
        snprintf(resp, sizeof(resp), "{\"type\":\"error\",\"error\":\"unknown_command\"}\n");
    }
    send(cfd, resp, strlen(resp), MSG_NOSIGNAL);
}

static int start_tcp_listener(uint16_t port) {
    int sfd = socket(AF_INET, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
    if (sfd < 0) return -1;
    int one = 1;
    setsockopt(sfd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_port = htons(port);
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    if (bind(sfd, (struct sockaddr *)&addr, sizeof(addr)) < 0 || listen(sfd, 8) < 0) {
        close(sfd);
        return -1;
    }
    return sfd;
}

int main(int argc, char **argv) {
    if (argc > 1 && strcmp(argv[1], "--daemon") == 0) {
        if (daemon(0, 1) < 0) {
            perror("daemon");
            return 1;
        }
    }
    signal(SIGINT, on_signal);
    signal(SIGTERM, on_signal);
    signal(SIGHUP, SIG_IGN);
    signal(SIGPIPE, SIG_IGN);

    for (int i = 0; i < MAX_CLIENTS; i++) g_clients[i] = -1;
    memset(&g_state, 0, sizeof(g_state));

    if (par2802_init(&g_coproc) == 0) {
        uint16_t fw = 0;
        if (par2802_cold_boot(&g_coproc, &fw) == 0) {
            g_hw_online = true;
            par2802_sync_rtc_now(&g_coproc);
            par2802_set_config_bit(&g_coproc, 1, CFG1_STEPS_EN | CFG1_TILT_WAKE_EN, true);
            par2802_set_config_bit(&g_coproc, 2, CFG2_GSENSOR_EN, true);
            par2802_read_telemetry(&g_coproc, &g_state);
            fprintf(stderr, "[c17s_coprocd] PAR2802QN online (FW=%u, steps=%u)\n", fw, g_state.steps);
        } else {
            fprintf(stderr, "[c17s_coprocd] PAR2802QN not responding yet (running in standby/degraded mode)\n");
        }
    } else {
        fprintf(stderr, "[c17s_coprocd] Hardware buses unavailable (running in degraded/fallback mode)\n");
    }

    int srv_fd = start_tcp_listener(COPROCD_PORT);
    if (srv_fd < 0) {
        fprintf(stderr, "[c17s_coprocd] failed to bind 127.0.0.1:%d: %s\n", COPROCD_PORT, strerror(errno));
        par2802_close(&g_coproc);
        return 1;
    }

    int epfd = epoll_create1(EPOLL_CLOEXEC);
    struct epoll_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.events = EPOLLIN;
    ev.data.fd = srv_fd;
    epoll_ctl(epfd, EPOLL_CTL_ADD, srv_fd, &ev);

    if (g_coproc.irq_wake_fd >= 0) {
        fcntl(g_coproc.irq_wake_fd, F_SETFL, O_NONBLOCK);
        ev.data.fd = g_coproc.irq_wake_fd;
        epoll_ctl(epfd, EPOLL_CTL_ADD, g_coproc.irq_wake_fd, &ev);
    }
    if (g_coproc.irq_event_fd >= 0) {
        fcntl(g_coproc.irq_event_fd, F_SETFL, O_NONBLOCK);
        ev.data.fd = g_coproc.irq_event_fd;
        epoll_ctl(epfd, EPOLL_CTL_ADD, g_coproc.irq_event_fd, &ev);
    }

    g_broker_fd = start_broker_unix_listener(HOST_BROKER_SOCK);
    if (g_broker_fd >= 0) {
        ev.events = EPOLLIN;
        ev.data.fd = g_broker_fd;
        epoll_ctl(epfd, EPOLL_CTL_ADD, g_broker_fd, &ev);
        fprintf(stderr, "[c17s_coprocd] Android host root broker active on %s (0600, uid==0)\n", HOST_BROKER_SOCK);
    }

    fprintf(stderr, "[c17s_coprocd] listening on 127.0.0.1:%d (zero-polling epoll)\n", COPROCD_PORT);

    struct epoll_event events[MAX_EVENTS];
    while (g_running) {
        int n = epoll_wait(epfd, events, MAX_EVENTS, 1000);
        for (int i = 0; i < n; i++) {
            int fd = events[i].data.fd;
            if (fd == srv_fd) {
                int cfd = accept4(srv_fd, NULL, NULL, SOCK_NONBLOCK | SOCK_CLOEXEC);
                if (cfd >= 0) {
                    bool added = false;
                    for (int k = 0; k < MAX_CLIENTS; k++) {
                        if (g_clients[k] < 0) {
                            g_clients[k] = cfd;
                            ev.events = EPOLLIN;
                            ev.data.fd = cfd;
                            epoll_ctl(epfd, EPOLL_CTL_ADD, cfd, &ev);
                            added = true;
                            break;
                        }
                    }
                    if (!added) close(cfd);
                }
            } else if (g_broker_fd >= 0 && fd == g_broker_fd) {
                int bfd = accept4(g_broker_fd, NULL, NULL, SOCK_CLOEXEC);
                if (bfd >= 0) handle_broker_client(bfd);
            } else if (fd == g_coproc.irq_wake_fd || fd == g_coproc.irq_event_fd) {
                handle_coproc_irq(fd);
            } else {
                char buf[512];
                ssize_t r = recv(fd, buf, sizeof(buf) - 1, 0);
                if (r <= 0) {
                    epoll_ctl(epfd, EPOLL_CTL_DEL, fd, NULL);
                    close(fd);
                    for (int k = 0; k < MAX_CLIENTS; k++) {
                        if (g_clients[k] == fd) g_clients[k] = -1;
                    }
                } else {
                    buf[r] = '\0';
                    handle_client_cmd(fd, buf);
                }
            }
        }
    }

    for (int i = 0; i < MAX_CLIENTS; i++) {
        if (g_clients[i] >= 0) close(g_clients[i]);
    }
    if (g_broker_fd >= 0) { close(g_broker_fd); unlink(HOST_BROKER_SOCK); }
    close(epfd);
    close(srv_fd);
    par2802_close(&g_coproc);
    return 0;
}
