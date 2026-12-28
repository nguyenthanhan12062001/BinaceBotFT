#!/usr/bin/env sh
cd "$(dirname "$0")"
command -v termux-wake-lock >/dev/null && termux-wake-lock
trap "exit 0" INT TERM
while true; do python bot.py; echo "Dừng, chạy lại sau 15s"; sleep 15; done
