#!/system/bin/sh
# Project Daily DrivrR — Clean Host Service Starter (0700 /data/adb/daily_drivrr)
# Starts ONLY c17s_coprocd (PixArt PAR2802QN hardware daemon on 127.0.0.1:7172).
# AI Agent runs 100% natively inside DailyDrivrR-Launcher (zero Kali chroot required).
BASE=/data/adb/daily_drivrr
BIN="$BASE/bin"
RUN="$BASE/run"
LOGS="$BASE/logs"

umask 077
mkdir -p "$BIN" "$RUN" "$LOGS"
chmod 0700 "$BASE" "$BIN" "$RUN" "$LOGS"

# Clean up any legacy world-writable /data/local/tmp staging directory
rm -rf /data/local/tmp/daily_drivrr 2>/dev/null || true

# Stop any prior instance cleanly
if [ -f "$RUN/coprocd.pid" ]; then
    kill "$(cat "$RUN/coprocd.pid")" 2>/dev/null || true
    rm -f "$RUN/coprocd.pid"
fi
if [ -f "$RUN/agentd.pid" ]; then
    kill "$(cat "$RUN/agentd.pid")" 2>/dev/null || true
    rm -f "$RUN/agentd.pid"
fi
pkill c17s_coprocd 2>/dev/null || true
sleep 1

# Wait briefly for Android boot completion when invoked from service.d
if [ "$(getprop sys.boot_completed)" != "1" ]; then
    for _i in 1 2 3 4 5 6 7 8 9 10; do
        [ "$(getprop sys.boot_completed)" = "1" ] && break
        sleep 2
    done
fi

# Start PixArt PAR2802QN Coprocessor Daemon (127.0.0.1:7172, zero-polling epoll)
setsid "$BIN/c17s_coprocd" >"$LOGS/coprocd.log" 2>&1 </dev/null &
echo $! >"$RUN/coprocd.pid"
sleep 1
