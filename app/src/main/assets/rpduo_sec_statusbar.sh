#!/system/bin/sh
# Retroid Pocket Duo (Android 16, sun/CQ7790S) — Secondary Display Status Bar & Root Bridge
# Designed to be run via:
#   Handheld Settings -> Advanced -> Run script as Root -> Download/rpduo_sec_statusbar.sh
# (No arguments needed: default action is "setup")
#
# Hardware facts (RPDuo_V1.0.0.108+ / V1.0.0.157+):
#   Top display    : displayId=0, 1920x1080 @ 369dpi, uniqueId=local:4630947039571902866
#   Bottom display : displayId=2, 1280x960  @ 320dpi, uniqueId=local:4630946671160541331
#   Bottom touch   : fts_ts_sec (typically /dev/input/event6, max X=1280, max Y=960)

set -u

APP_PKG="com.rpduo.secstatusbar"
LISTENER_COMPONENT="${APP_PKG}/${APP_PKG}.SecNotificationListener"
SERVICE_COMPONENT="${APP_PKG}/${APP_PKG}.SecStatusBarService"
ACTION_ROOT_READY="${APP_PKG}.ACTION_ROOT_READY"
ACTION_OPEN_SHADE="${APP_PKG}.ACTION_OPEN_SHADE"

SEC_DISPLAY_ID="${SEC_DISPLAY_ID:-2}"
SEC_UNIQUE_ID="${SEC_UNIQUE_ID:-local:4630946671160541331}"
SEC_TOUCH_NAME="${SEC_TOUCH_NAME:-fts_ts_sec}"
DISPLAY_SETTINGS_XML="/data/system/display_settings.xml"

BRIDGE_PORT="${BRIDGE_PORT:-47291}"
RUNTIME_DIR="/data/local/tmp/rpduo_secbar"
BRIDGE_HANDLER="${RUNTIME_DIR}/bridge_handler.sh"
BRIDGE_PID_FILE="${RUNTIME_DIR}/bridge.pid"
WATCHER_PID_FILE="${RUNTIME_DIR}/watcher.pid"
BRIDGE_LOG="${RUNTIME_DIR}/bridge.log"
WATCHER_LOG="${RUNTIME_DIR}/watcher.log"
LOG_TAG="rpduo_secbar"

# Swipe gesture thresholds (in normalized 0..1280 x 0..960 Display 2 pixels)
TOP_EDGE_MAX_Y="${TOP_EDGE_MAX_Y:-64}"
SWIPE_MIN_DY="${SWIPE_MIN_DY:-110}"
SWAP_XY="${SWAP_XY:-0}"
INVERT_X="${INVERT_X:-0}"
INVERT_Y="${INVERT_Y:-0}"

log_msg() {
    echo "[$LOG_TAG] $*"
}

require_privileged() {
    cur_uid="$(id -u)"
    if [ "$cur_uid" != "0" ] && [ "$cur_uid" != "2000" ]; then
        echo "ERROR: Please run as root (Handheld Settings -> Advanced -> Run script as Root) or via adb shell." >&2
        exit 1
    fi
}

require_root() {
    if [ "$(id -u)" != "0" ]; then
        echo "ERROR: Please run this command as root (Handheld Settings -> Advanced -> Run script as Root)." >&2
        exit 1
    fi
}

find_touch_dev() {
    dev=""
    if [ -r /proc/bus/input/devices ]; then
        dev="$(awk -v name="$SEC_TOUCH_NAME" '
            /^N: Name=/ { matched = (index($0, name) > 0) }
            /^H: Handlers=/ && matched {
                for (i = 1; i <= NF; i++) {
                    if ($i ~ /^event[0-9]+$/) {
                        print "/dev/input/" $i
                        exit
                    }
                }
            }
        ' /proc/bus/input/devices)"
    fi
    if [ -z "$dev" ] && [ -e /dev/input/event6 ]; then
        dev="/dev/input/event6"
    fi
    echo "$dev"
}

get_abs_max() {
    dev="$1"
    axis="$2"
    fallback="$3"
    # Use -pl so axis names like ABS_MT_POSITION_X are printed instead of hex codes
    val="$(getevent -pl "$dev" 2>/dev/null | grep "$axis" | sed -n 's/.*max \([0-9][0-9]*\).*/\1/p' | head -n 1)"
    if [ -n "$val" ] && [ "$val" -gt 0 ] 2>/dev/null; then
        echo "$val"
    else
        echo "$fallback"
    fi
}

detect_sec_unique_id() {
    found="$(dumpsys display 2>/dev/null | awk -v id="$SEC_DISPLAY_ID" '
        /mDisplayId=/ { in_disp = ($0 ~ ("mDisplayId=" id "([^0-9]|$)")) }
        in_disp && /uniqueId=/ {
            match($0, /uniqueId="?[^",} ]+"?/)
            if (RSTART > 0) {
                s = substr($0, RSTART + 9, RLENGTH - 9)
                gsub(/"/, "", s)
                print s
                exit
            }
        }
    ')"
    if [ -n "$found" ]; then
        echo "$found"
    else
        echo "$SEC_UNIQUE_ID"
    fi
}

grant_app_permissions() {
    log_msg "Granting permissions to $APP_PKG..."
    appops set "$APP_PKG" SYSTEM_ALERT_WINDOW allow 2>/dev/null || true
    appops set "$APP_PKG" WRITE_SETTINGS allow 2>/dev/null || true
    pm grant "$APP_PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null || true
    pm grant "$APP_PKG" android.permission.BLUETOOTH_CONNECT 2>/dev/null || true
    pm grant "$APP_PKG" android.permission.WRITE_SECURE_SETTINGS 2>/dev/null || true
    cmd notification allow_dnd "$APP_PKG" 2>/dev/null || true

    # Safely append notification listener without overwriting existing ones (e.g. CocoonShell)
    current_listeners="$(settings get secure enabled_notification_listeners 2>/dev/null || true)"
    case "$current_listeners" in
        ""|"null")
            settings put secure enabled_notification_listeners "$LISTENER_COMPONENT"
            ;;
        *"$LISTENER_COMPONENT"*)
            log_msg "Notification listener already enabled."
            ;;
        *)
            settings put secure enabled_notification_listeners "${current_listeners}:${LISTENER_COMPONENT}"
            ;;
    esac
    log_msg "Permissions granted."
}

kill_pidfile() {
    pf="$1"
    if [ -f "$pf" ]; then
        old_pid="$(cat "$pf" 2>/dev/null || true)"
        if [ -n "$old_pid" ]; then
            kill "$old_pid" 2>/dev/null || true
        fi
        rm -f "$pf"
    fi
}

write_bridge_handler() {
    mkdir -p "$RUNTIME_DIR"
    cat <<'HANDLER_EOF' > "$BRIDGE_HANDLER"
#!/system/bin/sh
# Per-connection allowlisted root bridge handler for com.rpduo.secstatusbar
APP_PKG="com.rpduo.secstatusbar"
LISTENER_COMPONENT="${APP_PKG}/${APP_PKG}.SecNotificationListener"

read -r cmd arg1 arg2 _rest || exit 0
# Strip CR if present
cmd="$(printf '%s' "$cmd" | tr -d '\r')"
arg1="$(printf '%s' "$arg1" | tr -d '\r')"
arg2="$(printf '%s' "$arg2" | tr -d '\r')"

case "$cmd" in
    PING)
        echo "OK PONG"
        ;;
    STATUS)
        p0="$(cat /sys/class/backlight/panel0-backlight/brightness 2>/dev/null || echo -1)"
        p1="$(cat /sys/class/backlight/panel1-backlight/brightness 2>/dev/null || echo -1)"
        fan="$(settings get system fan_mode 2>/dev/null || echo 4)"
        hz="$(settings get system peak_refresh_rate 2>/dev/null || echo 120)"
        echo "OK p0=$p0 p1=$p1 fan=$fan hz=$hz"
        ;;
    GRANT)
        appops set "$APP_PKG" SYSTEM_ALERT_WINDOW allow 2>/dev/null || true
        appops set "$APP_PKG" WRITE_SETTINGS allow 2>/dev/null || true
        pm grant "$APP_PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null || true
        pm grant "$APP_PKG" android.permission.BLUETOOTH_CONNECT 2>/dev/null || true
        pm grant "$APP_PKG" android.permission.WRITE_SECURE_SETTINGS 2>/dev/null || true
        cmd notification allow_dnd "$APP_PKG" 2>/dev/null || true
        cur="$(settings get secure enabled_notification_listeners 2>/dev/null || true)"
        case "$cur" in
            ""|"null") settings put secure enabled_notification_listeners "$LISTENER_COMPONENT" ;;
            *"$LISTENER_COMPONENT"*) ;;
            *) settings put secure enabled_notification_listeners "${cur}:${LISTENER_COMPONENT}" ;;
        esac
        echo "OK GRANTED"
        ;;
    BRIGHTNESS)
        case "$arg1" in
            0|1)
                case "$arg2" in
                    ''|*[!0-9]*) echo "ERR BAD_VALUE" ;;
                    *)
                        echo "$arg2" > "/sys/class/backlight/panel${arg1}-backlight/brightness" 2>/dev/null \
                            && echo "OK" || echo "ERR WRITE_FAILED"
                        ;;
                esac
                ;;
            *) echo "ERR BAD_PANEL" ;;
        esac
        ;;
    VOL_SEC)
        case "$arg1" in
            ''|*[!0-9]*) echo "ERR BAD_VALUE" ;;
            *)
                settings put system secondary_screen_volume_level "$arg1" 2>/dev/null || true
                echo "OK"
                ;;
        esac
        ;;
    VOL_SEC_HP)
        case "$arg1" in
            ''|*[!0-9]*) echo "ERR BAD_VALUE" ;;
            *)
                settings put system secondary_screen_volume_level_for_headphones "$arg1" 2>/dev/null || true
                echo "OK"
                ;;
        esac
        ;;
    WIFI)
        case "$arg1" in
            enable|disable)
                svc wifi "$arg1" >/dev/null 2>&1 \
                    || cmd wifi set-wifi-enabled "$( [ "$arg1" = "enable" ] && echo enabled || echo disabled )" >/dev/null 2>&1
                echo "OK"
                ;;
            *) echo "ERR BAD_ARG" ;;
        esac
        ;;
    BT)
        case "$arg1" in
            enable|disable)
                svc bluetooth "$arg1" >/dev/null 2>&1 \
                    || cmd bluetooth_manager "$arg1" >/dev/null 2>&1
                echo "OK"
                ;;
            *) echo "ERR BAD_ARG" ;;
        esac
        ;;
    REFRESH)
        case "$arg1" in
            60|120)
                rate="${arg1}.0"
                settings put system min_refresh_rate "$rate" 2>/dev/null || true
                settings put system peak_refresh_rate "$rate" 2>/dev/null || true
                echo "OK"
                ;;
            *) echo "ERR BAD_HZ" ;;
        esac
        ;;
    FAN)
        case "$arg1" in
            0|1|4|5)
                settings put system fan_mode "$arg1" 2>/dev/null || true
                am broadcast -a settings.notify.update.fan.ui.action >/dev/null 2>&1 || true
                echo "OK"
                ;;
            *) echo "ERR BAD_FAN" ;;
        esac
        ;;
    PERF)
        case "$arg1" in
            0|1|2)
                settings put system performance_mode "$arg1" 2>/dev/null && echo "OK" || echo "ERR PERF_FAILED"
                ;;
            *) echo "ERR BAD_PERF" ;;
        esac
        ;;
    ROTATE)
        case "$arg1" in
            0|1)
                settings put system accelerometer_rotation "$arg1" 2>/dev/null && echo "OK" || echo "ERR ROTATE_FAILED"
                ;;
            *) echo "ERR BAD_ARG" ;;
        esac
        ;;
    DND)
        case "$arg1" in
            0|1)
                cmd notification set_dnd "$( [ "$arg1" = "1" ] && echo on || echo off )" >/dev/null 2>&1 \
                    || settings put global zen_mode "$arg1" 2>/dev/null
                echo "OK"
                ;;
            *) echo "ERR BAD_ARG" ;;
        esac
        ;;
    AWAKE)
        case "$arg1" in
            0|1)
                settings put system keep_screen_on "$arg1" 2>/dev/null && echo "OK" || echo "ERR AWAKE_FAILED"
                ;;
            *) echo "ERR BAD_ARG" ;;
        esac
        ;;
    NIGHT)
        case "$arg1" in
            0|1)
                settings put secure night_display_activated "$arg1" 2>/dev/null && echo "OK" || echo "ERR NIGHT_FAILED"
                ;;
            *) echo "ERR BAD_ARG" ;;
        esac
        ;;
    SAVER)
        case "$arg1" in
            0|1)
                cmd power set-mode "$arg1" >/dev/null 2>&1 \
                    || settings put global low_power "$arg1" 2>/dev/null
                echo "OK"
                ;;
            *) echo "ERR BAD_ARG" ;;
        esac
        ;;
    AIRPLANE)
        case "$arg1" in
            0|1)
                cmd connectivity airplane-mode "$( [ "$arg1" = "1" ] && echo enable || echo disable )" >/dev/null 2>&1 \
                    || settings put global airplane_mode_on "$arg1" 2>/dev/null
                echo "OK"
                ;;
            *) echo "ERR BAD_ARG" ;;
        esac
        ;;
    FOCUSLOCK)
        case "$arg1" in
            0|1)
                settings put system screen_focus_lock "$arg1" 2>/dev/null || true
                settings put system enable_system_key_focus_lock "$arg1" 2>/dev/null || true
                echo "OK"
                ;;
            *) echo "ERR BAD_ARG" ;;
        esac
        ;;
    SCREENSHOT)
        ts="$(date +%Y%m%d_%H%M%S)"
        mkdir -p /sdcard/Pictures/Screenshots
        screencap -d 4630946671160541331 -p "/sdcard/Pictures/Screenshots/RPDuo_Bottom_${ts}.png" >/dev/null 2>&1 \
            || screencap -p "/sdcard/Pictures/Screenshots/RPDuo_${ts}.png" >/dev/null 2>&1
        echo "OK"
        ;;
    SHADE)
        case "$arg1" in
            settings)
                cmd statusbar expand-settings >/dev/null 2>&1 && echo "OK" || echo "ERR SHADE_FAILED"
                ;;
            notifications)
                cmd statusbar expand-notifications >/dev/null 2>&1 && echo "OK" || echo "ERR SHADE_FAILED"
                ;;
            collapse)
                cmd statusbar collapse >/dev/null 2>&1 && echo "OK" || echo "ERR SHADE_FAILED"
                ;;
            *) echo "ERR BAD_SHADE" ;;
        esac
        ;;
    *)
        echo "ERR UNKNOWN_CMD"
        ;;
esac
HANDLER_EOF
    chmod 755 "$BRIDGE_HANDLER"
}

start_bridge_daemon() {
    mkdir -p "$RUNTIME_DIR"
    kill_pidfile "$BRIDGE_PID_FILE"
    # Also clean up any previous nc listener on our port
    pkill -f "nc -L -s 127.0.0.1 -p ${BRIDGE_PORT}" 2>/dev/null || true
    write_bridge_handler
    setsid nohup nc -L -s 127.0.0.1 -p "$BRIDGE_PORT" /system/bin/sh "$BRIDGE_HANDLER" </dev/null >"$BRIDGE_LOG" 2>&1 &
    echo "$!" > "$BRIDGE_PID_FILE"
    sleep 0.2
    log_msg "Started root bridge daemon on 127.0.0.1:${BRIDGE_PORT} (pid $!)"
}

trigger_app_shade() {
    which_panel="$1" # notifications | settings
    # Ask the companion app to slide open its Display 2 shade directly
    am broadcast -a "$ACTION_OPEN_SHADE" -p "$APP_PKG" --es panel "$which_panel" >/dev/null 2>&1 || true
}

run_swipe_watcher_loop() {
    tdev="$(find_touch_dev)"
    if [ -z "$tdev" ] || [ ! -e "$tdev" ]; then
        log_msg "ERROR: Could not find secondary touchscreen device ($SEC_TOUCH_NAME)."
        exit 1
    fi

    max_x="$(get_abs_max "$tdev" "ABS_MT_POSITION_X" 1280)"
    max_y="$(get_abs_max "$tdev" "ABS_MT_POSITION_Y" 960)"
    log_msg "Watching $tdev (max X=$max_x, Y=$max_y; TOP_EDGE_MAX_Y=$TOP_EDGE_MAX_Y, SWIPE_MIN_DY=$SWIPE_MIN_DY)"

    tracking=0
    triggered=0
    start_x=-1
    start_y=-1
    cur_x=-1
    cur_y=-1

    getevent -l "$tdev" 2>/dev/null | while read -r ev_type ev_code ev_val; do
        case "$ev_code" in
            ABS_MT_TRACKING_ID)
                if [ "$ev_val" = "ffffffff" ]; then
                    tracking=0
                    triggered=0
                    start_x=-1
                    start_y=-1
                else
                    tracking=1
                    triggered=0
                    start_x=-1
                    start_y=-1
                fi
                ;;
            ABS_MT_POSITION_X)
                raw_x=$((0x$ev_val))
                cur_x=$(( raw_x * 1280 / max_x ))
                if [ "$start_x" -lt 0 ]; then
                    start_x="$cur_x"
                fi
                ;;
            ABS_MT_POSITION_Y)
                raw_y=$((0x$ev_val))
                cur_y=$(( raw_y * 960 / max_y ))
                if [ "$start_y" -lt 0 ]; then
                    start_y="$cur_y"
                fi
                ;;
            SYN_REPORT)
                if [ "$tracking" -eq 1 ] && [ "$triggered" -eq 0 ] && [ "$start_x" -ge 0 ] && [ "$start_y" -ge 0 ]; then
                    sx="$start_x"; sy="$start_y"; cx="$cur_x"; cy="$cur_y"
                    if [ "$SWAP_XY" = "1" ]; then
                        tmp="$sx"; sx="$sy"; sy="$tmp"
                        tmp="$cx"; cx="$cy"; cy="$tmp"
                    fi
                    if [ "$INVERT_X" = "1" ]; then
                        sx=$((1280 - sx))
                        cx=$((1280 - cx))
                    fi
                    if [ "$INVERT_Y" = "1" ]; then
                        sy=$((960 - sy))
                        cy=$((960 - cy))
                    fi

                    dy=$((cy - sy))
                    if [ "$sy" -le "$TOP_EDGE_MAX_Y" ] && [ "$dy" -ge "$SWIPE_MIN_DY" ]; then
                        triggered=1
                        if [ "$cx" -ge 640 ]; then
                            log_msg "Top-right swipe (x=$sx->$cx, y=$sy->$cy) -> settings"
                            trigger_app_shade settings
                        else
                            log_msg "Top-left swipe (x=$sx->$cx, y=$sy->$cy) -> notifications"
                            trigger_app_shade notifications
                        fi
                    fi
                fi
                ;;
        esac
    done
}

start_swipe_watcher_bg() {
    mkdir -p "$RUNTIME_DIR"
    kill_pidfile "$WATCHER_PID_FILE"
    pkill -f "rpduo_sec_statusbar.*watch-swipe" 2>/dev/null || true
    self_copy="${RUNTIME_DIR}/rpduo_sec_statusbar.sh"
    cp -f "$0" "$self_copy" 2>/dev/null || true
    chmod 755 "$self_copy" 2>/dev/null || true
    setsid nohup /system/bin/sh "$self_copy" watch-swipe </dev/null >"$WATCHER_LOG" 2>&1 &
    echo "$!" > "$WATCHER_PID_FILE"
    sleep 0.2
    log_msg "Started Display 2 swipe watcher in background (pid $!)"
}

cmd_setup() {
    require_privileged
    grant_app_permissions
    start_bridge_daemon
    start_swipe_watcher_bg

    # Notify companion app that bridge & permissions are active
    am broadcast -a "$ACTION_ROOT_READY" -p "$APP_PKG" --ei port "$BRIDGE_PORT" >/dev/null 2>&1 || true
    log_msg "Setup complete! Display 2 status bar & bridge are active (uid=$(id -u))."
}

cmd_stop_daemons() {
    require_privileged
    kill_pidfile "$BRIDGE_PID_FILE"
    kill_pidfile "$WATCHER_PID_FILE"
    pkill -f "nc -L -s 127.0.0.1 -p ${BRIDGE_PORT}" 2>/dev/null || true
    pkill -f "rpduo_sec_statusbar.*watch-swipe" 2>/dev/null || true
    log_msg "Stopped root bridge and swipe watcher daemons."
}

cmd_status() {
    uid="$(detect_sec_unique_id)"
    tdev="$(find_touch_dev)"
    echo "=== Retroid Pocket Duo Display 2 Diagnostics ==="
    echo "Target displayId  : $SEC_DISPLAY_ID"
    echo "Detected uniqueId : $uid"
    echo "Touch device      : ${tdev:-NOT FOUND}"
    echo "Bridge port       : 127.0.0.1:${BRIDGE_PORT}"
    if [ -f "$BRIDGE_PID_FILE" ] && kill -0 "$(cat "$BRIDGE_PID_FILE" 2>/dev/null)" 2>/dev/null; then
        echo "Root bridge       : RUNNING (pid $(cat "$BRIDGE_PID_FILE"))"
    else
        echo "Root bridge       : STOPPED"
    fi
    if [ -f "$WATCHER_PID_FILE" ] && kill -0 "$(cat "$WATCHER_PID_FILE" 2>/dev/null)" 2>/dev/null; then
        echo "Swipe watcher     : RUNNING (pid $(cat "$WATCHER_PID_FILE"))"
    else
        echo "Swipe watcher     : STOPPED"
    fi
    echo "Overlay appop     : $(appops get "$APP_PKG" SYSTEM_ALERT_WINDOW 2>&1)"
    echo "Notif listeners   : $(settings get secure enabled_notification_listeners 2>&1)"
}

cmd_enable_decors() {
    require_root enable-decors
    uid="$(detect_sec_unique_id)"
    if [ -f "$DISPLAY_SETTINGS_XML" ]; then
        cp -p "$DISPLAY_SETTINGS_XML" "${DISPLAY_SETTINGS_XML}.orig"
        log_msg "Backed up existing display_settings.xml to ${DISPLAY_SETTINGS_XML}.orig"
    fi
    cat <<EOF > "$DISPLAY_SETTINGS_XML"
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<display-settings>
    <config identifier="0" />
    <display name="$uid" shouldShowSystemDecors="true" shouldShowIme="true" />
</display-settings>
EOF
    chown system:system "$DISPLAY_SETTINGS_XML" 2>/dev/null || true
    chmod 600 "$DISPLAY_SETTINGS_XML"
    restorecon "$DISPLAY_SETTINGS_XML" 2>/dev/null || true
    log_msg "Wrote $DISPLAY_SETTINGS_XML for $uid. Reboot required."
}

cmd_revert() {
    require_root revert
    cmd_stop_daemons
    if [ -f "${DISPLAY_SETTINGS_XML}.orig" ]; then
        cp -p "${DISPLAY_SETTINGS_XML}.orig" "$DISPLAY_SETTINGS_XML"
        chown system:system "$DISPLAY_SETTINGS_XML" 2>/dev/null || true
        chmod 600 "$DISPLAY_SETTINGS_XML"
        restorecon "$DISPLAY_SETTINGS_XML" 2>/dev/null || true
        log_msg "Restored $DISPLAY_SETTINGS_XML from .orig"
    fi
}

case "${1:-setup}" in
    setup)         cmd_setup ;;
    status)        cmd_status ;;
    bridge)        require_privileged; start_bridge_daemon ;;
    watch-swipe)   require_privileged; run_swipe_watcher_loop ;;
    stop-daemons)  cmd_stop_daemons ;;
    enable-decors) cmd_enable_decors ;;
    revert)        cmd_revert ;;
    *)
        echo "Usage: sh $0 {setup|status|bridge|watch-swipe|stop-daemons|enable-decors|revert}"
        exit 1
        ;;
esac
