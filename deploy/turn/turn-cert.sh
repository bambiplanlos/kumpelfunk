#!/bin/sh
# Nach /usr/local/bin/kumpelfunk-turn-cert. Caddy erneuert das Zertifikat selbst, coturn braucht eine lesbare Kopie.
set -eu
FROM=/var/lib/caddy/.local/share/caddy/certificates/acme-v02.api.letsencrypt.org-directory/kumpelfunk.de/kumpelfunk.de
TO=/etc/turnserver
cmp -s "$FROM.crt" "$TO/cert.pem" && cmp -s "$FROM.key" "$TO/key.pem" && exit 0
# Nur übernehmen, was zusammenpasst: Caddy könnte gerade mitten im Schreiben sein.
[ "$(openssl x509 -in "$FROM.crt" -noout -pubkey)" = "$(openssl pkey -in "$FROM.key" -pubout)" ]
install -o root -g turnserver -m 640 "$FROM.crt" "$TO/cert.pem"
install -o root -g turnserver -m 640 "$FROM.key" "$TO/key.pem"
# USR2 lädt nur das Zertifikat neu, laufende Gespräche bleiben bestehen.
systemctl is-active --quiet coturn && systemctl kill --kill-whom=main -s USR2 coturn
exit 0
