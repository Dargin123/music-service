#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
umask 077
python3 -m venv .venv
.venv/bin/python -m pip install -r deploy/requirements.txt
.venv/bin/python -c 'from pathlib import Path; import secrets; p=Path(".server-secret"); p.exists() or p.write_text(secrets.token_urlsafe(64))'
export DJANGO_SETTINGS_MODULE=config.server
export MUSIC_TUNNEL_ONLY=1
.venv/bin/python manage.py migrate --noinput
mkdir -p media server-files
chmod 700 media server-files
chmod 600 db.sqlite3 .server-secret
.venv/bin/python manage.py collectstatic --noinput --clear
.venv/bin/python manage.py check
.venv/bin/python -m pip freeze > deploy/installed.txt
mkdir -p "$HOME/.config/systemd/user"
cat > "$HOME/.config/systemd/user/music.service" <<EOF
[Unit]
Description=Music service (SSH tunnel access)
After=network.target

[Service]
WorkingDirectory=$PWD
Environment=DJANGO_SETTINGS_MODULE=config.server
Environment=MUSIC_TUNNEL_ONLY=1
ExecStart=$PWD/.venv/bin/gunicorn config.wsgi:application --bind 127.0.0.1:18000 --workers 2 --threads 4 --timeout 120 --access-logfile - --error-logfile -
Restart=on-failure
RestartSec=5
UMask=0077
NoNewPrivileges=true

[Install]
WantedBy=default.target
EOF
systemctl --user daemon-reload
systemctl --user enable --now music.service
systemctl --user is-active music.service
