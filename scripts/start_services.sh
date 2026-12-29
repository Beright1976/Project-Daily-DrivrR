#!/system/bin/sh
# Project Daily DrivrR — On-Device Persistent Service Starter (runs as root)
DIR=/data/local/tmp/daily_drivrr

# Stop existing instances cleanly via PID files
if [ -f "$DIR/coprocd.pid" ]; then
    kill "$(cat "$DIR/coprocd.pid")" 2>/dev/null || true
    rm -f "$DIR/coprocd.pid"
fi
if [ -f "$DIR/agentd.pid" ]; then
    kill "$(cat "$DIR/agentd.pid")" 2>/dev/null || true
    rm -f "$DIR/agentd.pid"
fi
sleep 1

# Disable stock double-tap-power-to-camera so c17s_coprocd opens Recents cleanly
settings put secure camera_double_tap_power_gesture_disabled 1 2>/dev/null || true

# Start PixArt PAR2802QN + Power Double-Tap Recents daemon detached from ADB session
setsid "$DIR/c17s_coprocd" >"$DIR/coprocd.log" 2>&1 </dev/null &
echo $! >"$DIR/coprocd.pid"

# Start R1-inspired AI Agent Gateway (127.0.0.1:7171) inside Kali chroot, detached via setsid
if [ -x /data/local/nhsystem/kalifs/usr/bin/python3 ]; then
    cp "$DIR/dd_agentd.py" /data/local/nhsystem/kalifs/tmp/dd_agentd.py
    setsid chroot /data/local/nhsystem/kalifs /usr/bin/python3 /tmp/dd_agentd.py >"$DIR/agentd.log" 2>&1 </dev/null &
    echo $! >"$DIR/agentd.pid"
fi
sleep 1
