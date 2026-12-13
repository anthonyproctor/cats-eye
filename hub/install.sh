#!/usr/bin/env bash
# Cats Eye hub installer for Raspberry Pi OS / Debian / Ubuntu. Safe to run again (it updates in place).
# It installs one release (a pinned tag, never "main") and checks every file against the checksums below,
# which scripts/release.sh writes for that release. Download it, look at it, then run it:
#   curl -fsSLO https://raw.githubusercontent.com/anthonyproctor/cats-eye/v1.30.1/hub/install.sh
#   less install.sh && sudo bash install.sh
# Uninstall:  sudo bash install.sh --uninstall
set -euo pipefail
umask 077
REF="${CATSEYE_REF:-v1.30.1}"
RAW="https://raw.githubusercontent.com/anthonyproctor/cats-eye/$REF/hub"
APP=/opt/catseye-hub; DATA=/var/lib/catseye-hub; KEYDIR=/etc/catseye-hub
# --- checksums (written by scripts/release.sh; do not edit by hand) ---
SUM_catseye_hub_py="7cb88bc9865d8ba67e35feb81e8880f36a708fbeef8a753bca13aaf1ef420554"
SUM_catseye_hub_service="3878724c6d11a5863447e9b8092d8afc35c61c3df7c58c17c1344451c8a19fc7"
SUM_catseye_intros_py="bdde79ac58d54088d760cf40dc8e491ffb4601971c20fd134d4caa2c47a7098a"
SUM_catseye_intro_job_py="caba2b2b5fbb294f6c0a013bacf96e7bfffd9b8c8ddd735fdffdcbef1f17efcd"
SUM_catseye_hub_avahi_service="e9e046ac48c37678731c4ed0e3f49e2b10954170689219b2a4d8e67dc7419895"
# --- end checksums ---
[ "$(id -u)" = 0 ] || { echo "Run with sudo."; exit 1; }

if [ "${1:-}" = "--uninstall" ]; then
  systemctl disable --now catseye-hub 2>/dev/null || true
  rm -f /etc/systemd/system/catseye-hub.service /etc/avahi/services/catseye-hub.service
  systemctl daemon-reload; systemctl reload avahi-daemon 2>/dev/null || true
  rm -rf "$APP"
  echo "Removed the hub. Your data is still in $DATA and the key in $KEYDIR (delete them yourself if you want it gone)."
  exit 0
fi

command -v python3 >/dev/null || { apt-get update -qq && apt-get install -y -qq python3; }
# Protocol 3 (pairing keys and sealed secrets) needs python3-cryptography from apt (38 or newer), never pip.
python3 -c 'import cryptography' 2>/dev/null || { apt-get update -qq && apt-get install -y -qq python3-cryptography; }
command -v sha256sum >/dev/null || { echo "Needs sha256sum (coreutils)."; exit 1; }
python3 -c 'import sys, sqlite3; assert sys.version_info >= (3, 9)' || { echo "Needs Python 3.9 or newer."; exit 1; }
id catseye >/dev/null 2>&1 || useradd --system --home "$DATA" --shell /usr/sbin/nologin catseye
mkdir -p "$APP" "$DATA" "$KEYDIR"
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT

# Fetches a file (from this folder when run from a checkout, else from the pinned release), checks its
# checksum, and only then moves it into place. Mode 644 for code, so the service user can read it.
fetch() {
  local name="$1" dest="$2" var want got
  var="SUM_$(echo "$name" | tr '.-' '__')"; want="${!var}"
  if [ -f "$(dirname "$0")/$name" ]; then cp "$(dirname "$0")/$name" "$TMP/$name"; else curl -fsSL "$RAW/$name" -o "$TMP/$name"; fi
  got=$(sha256sum "$TMP/$name" | awk '{print $1}')
  if [ "$got" != "$want" ]; then echo "Checksum mismatch for $name (release $REF). Not installed."; exit 1; fi
  install -m 644 "$TMP/$name" "$dest"
}
fetch catseye_hub.py "$APP/catseye_hub.py"
# The intro job (off unless serve --intro-job; it also needs ffmpeg and fpcalc from libchromaprint-tools).
fetch catseye_intros.py "$APP/catseye_intros.py"
fetch catseye_intro_job.py "$APP/catseye_intro_job.py"
fetch catseye-hub.service /etc/systemd/system/catseye-hub.service
chown -R catseye:catseye "$DATA" "$KEYDIR"; chmod 700 "$DATA" "$KEYDIR"
# The service keeps /etc/catseye-hub read-only, so the key is made here, before the first start. Never overwritten.
sudo -u catseye python3 "$APP/catseye_hub.py" key-init --key-file "$KEYDIR/hub.key"
chmod 600 "$KEYDIR/hub.key"
if [ -d /etc/avahi/services ]; then fetch catseye-hub.avahi.service /etc/avahi/services/catseye-hub.service; systemctl reload avahi-daemon 2>/dev/null || true; fi
systemctl daemon-reload
systemctl enable catseye-hub >/dev/null
systemctl restart catseye-hub
sleep 2
IP=$(hostname -I 2>/dev/null | awk '{print $1}')
CODE_CMD="sudo -u catseye python3 $APP/catseye_hub.py code --db $DATA/hub.db --key-file $KEYDIR/hub.key"
echo
echo "Cats Eye hub $REF is running at http://${IP:-the Pi address}:8765"
echo "Pair a TV: run   $CODE_CMD"
echo "  then type that address and the 8-digit code on the TV's setup page."
echo "Pair the catseye tool on your computer:   $CODE_CMD --admin"
echo "Back up $KEYDIR/hub.key somewhere safe; it unlocks the stored logins."
