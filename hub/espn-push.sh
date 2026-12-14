#!/bin/bash
# Copies the ESPN cookie file from this Mac to the hub box's fetcher (1.33). Run it after signing in to espn.com again,
# when Fantasy says it needs a fresh ESPN login.
#
#   CATSEYE_HUB_SSH=user@hub-box bash espn-push.sh      (or: bash espn-push.sh user@hub-box)
#
# The cookie file is sent on ssh's stdin only: never in argv, the environment, a temp file, shell history or the hub
# box's home folder. The far side runs install-fantasy --from-file - under sudo -n (never prompts on that stdin),
# which writes /etc/catseye-feeds/espn.json 600 for catseye-feeds. The fetcher sees the new file by its mtime and
# starts calling ESPN again; no restart needed. Nothing secret is printed.
#   CATSEYE_HUB_SSH   the hub box, user@host (or the first argument); that user needs passwordless sudo there
#   ESPN_COOKIE_FILE  the cookie file (default ~/.config/espn-draft/config.json; JSON with espn_s2, swid, league_id, team_id)
set -euo pipefail
F="${ESPN_COOKIE_FILE:-$HOME/.config/espn-draft/config.json}"
HUB="${CATSEYE_HUB_SSH:-${1:-}}"
[ -n "$HUB" ] || { echo "usage: CATSEYE_HUB_SSH=user@hub-box bash espn-push.sh" >&2; exit 2; }
[ -f "$F" ] && [ ! -L "$F" ] || { echo "espn-push: $F isn't a plain file" >&2; exit 1; }
MODE=$(stat -f %Lp "$F" 2>/dev/null || stat -c %a "$F")
[ "$MODE" = 600 ] || { echo "espn-push: chmod 600 $F first" >&2; exit 1; }
ssh -o BatchMode=yes -- "$HUB" 'sudo -n python3 /opt/catseye-feeds/catseye_feeds.py install-fantasy --from-file -' < "$F"
ssh -o BatchMode=yes -- "$HUB" 'sudo -n python3 /opt/catseye-feeds/catseye_feeds.py status' </dev/null
