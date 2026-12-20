#!/bin/sh
# Start Xvfb on display :99, wait until it accepts clients, then run the given command with software OpenGL.
set -eu

Xvfb :99 -screen 0 1280x720x24 -nolisten tcp >/tmp/xvfb.log 2>&1 &
xvfb_pid=$!

tries=0
until [ -S /tmp/.X11-unix/X99 ]; do
    if ! kill -0 "$xvfb_pid" 2>/dev/null; then
        echo "headless: Xvfb did not start:" >&2
        cat /tmp/xvfb.log >&2
        exit 1
    fi

    tries=$((tries + 1))
    if [ "$tries" -gt 100 ]; then
        echo "headless: Xvfb did not open display :99 in 10 seconds" >&2
        exit 1
    fi

    sleep 0.1
done

export DISPLAY=:99
export LIBGL_ALWAYS_SOFTWARE=1
export ATLANTIS_HEADLESS=1
exec "$@"
