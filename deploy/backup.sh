#!/usr/bin/env bash
# Tägliche Kopie der Kontodatenbank, verschlüsselt mit dem öffentlichen Schlüssel in /etc/kumpelfunk/backup.pub.
# Den geheimen Schlüssel hat nur der Betreiber. Bilder und Nachrichteninhalte sind ohnehin nicht lesbar.
set -euo pipefail
umask 077
dir=/var/backups/kumpelfunk
mkdir -p "$dir"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
sqlite3 /var/lib/kumpelfunk/kumpelfunk.db ".backup '$tmp/kumpelfunk.db'"
gzip "$tmp/kumpelfunk.db"
age -R /etc/kumpelfunk/backup.pub -o "$dir/$(date +%F).db.gz.age" "$tmp/kumpelfunk.db.gz"
find "$dir" -name '*.age' -mtime +13 -delete
