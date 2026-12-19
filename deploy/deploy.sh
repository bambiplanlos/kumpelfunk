#!/usr/bin/env bash
# Bringt Server und Webseite auf den Mietserver. Voraussetzung: "ssh kumpelfunk" funktioniert.
# Aufruf: deploy/deploy.sh
set -euo pipefail
cd "$(dirname "$0")/.."
# Platzhalter dürfen nie online gehen.
if grep -ql "{{" web/*.html; then echo "Abbruch: In web/ fehlen noch Angaben ({{...}})." >&2; exit 1; fi
./gradlew -q :server:distTar
tar=$(ls server/build/distributions/server*.tar | head -1)
scp -q "$tar" deploy/Caddyfile deploy/kumpelfunk.service deploy/backup.sh kumpelfunk:/root/
ssh kumpelfunk 'rm -rf /root/web' && scp -qr web kumpelfunk:/root/web
ssh kumpelfunk 'bash -s' <<'R'
set -euo pipefail
rm -rf /opt/kumpelfunk.new && mkdir -p /opt/kumpelfunk.new
tar -xf /root/server*.tar -C /opt/kumpelfunk.new --strip-components=1
rm -rf /opt/kumpelfunk.old; [ -d /opt/kumpelfunk ] && mv /opt/kumpelfunk /opt/kumpelfunk.old
mv /opt/kumpelfunk.new /opt/kumpelfunk
install -m 644 /root/kumpelfunk.service /etc/systemd/system/kumpelfunk.service
caddy validate --adapter caddyfile --config /root/Caddyfile >/dev/null 2>/root/caddy.err || { cat /root/caddy.err >&2; exit 1; }
install -m 644 /root/Caddyfile /etc/caddy/Caddyfile
install -m 755 /root/backup.sh /usr/local/bin/kumpelfunk-backup
printf '[Unit]\nDescription=Kumpelfunk-Sicherung\n[Service]\nType=oneshot\nExecStart=/usr/local/bin/kumpelfunk-backup\n' > /etc/systemd/system/kumpelfunk-backup.service
printf '[Timer]\nOnCalendar=*-*-* 03:30\nPersistent=true\n[Install]\nWantedBy=timers.target\n' > /etc/systemd/system/kumpelfunk-backup.timer
rm -rf /srv/kumpelfunk; mkdir -p /srv/kumpelfunk && cp -r /root/web/. /srv/kumpelfunk/ && chmod -R a+rX /srv/kumpelfunk
# Verwaltungsbefehle: kumpelfunk invite 15 30
cat > /usr/local/bin/kumpelfunk <<'X'
#!/bin/sh
exec runuser -u kumpelfunk -- env KUMPELFUNK_DATA=/var/lib/kumpelfunk java -cp '/opt/kumpelfunk/lib/*' de.kumpelfunk.server.MainKt "$@"
X
chmod 755 /usr/local/bin/kumpelfunk
systemctl daemon-reload
systemctl enable -q kumpelfunk caddy
systemctl enable -q --now kumpelfunk-backup.timer
systemctl restart kumpelfunk caddy
rm -rf /root/server*.tar /root/Caddyfile /root/caddy.err /root/kumpelfunk.service /root/backup.sh /root/web
R
echo "Fertig."
