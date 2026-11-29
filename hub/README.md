# Cats Eye home hub

One small Python file (`catseye_hub.py`) that keeps profiles, lists, history and resume points in step across
the TVs in the house, holds the shared provider logins (encrypted), and hands out stream leases so two TVs never
fight over one login. Python 3 standard library plus SQLite; no packages to install. It idles at a few MB of RAM,
which suits a Raspberry Pi 3.

Sync only works while the hub is on. If it's off, every TV keeps working on its own and catches up later.

## Raspberry Pi (Raspberry Pi OS or Debian)

```sh
sudo useradd --system --home /var/lib/catseye-hub --shell /usr/sbin/nologin catseye
sudo mkdir -p /opt/catseye-hub /var/lib/catseye-hub /etc/catseye-hub
sudo cp catseye_hub.py /opt/catseye-hub/
sudo chown catseye:catseye /var/lib/catseye-hub /etc/catseye-hub
sudo chmod 700 /etc/catseye-hub
sudo cp catseye-hub.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now catseye-hub
journalctl -u catseye-hub -n 20      # shows the pairing code and that it started
```

Pair a TV: on the TV, Settings > Sync > Pair with a hub, then type the 6-digit code. Get a fresh code any time:

```sh
sudo -u catseye python3 /opt/catseye-hub/catseye_hub.py code --db /var/lib/catseye-hub/hub.db --key-file /etc/catseye-hub/hub.key
```

The key file (`/etc/catseye-hub/hub.key`) encrypts the stored logins. Keep it apart from the database and back it
up separately; without it the stored logins can't be read (lists and history don't need it).

Discovery: `--mdns` answers `_catseye._tcp` so TVs find the hub on their own. If your network blocks multicast,
type the address on the TV instead (`http://<pi address>:8765`). Only home-network and Tailscale (100.64.0.0/10)
addresses are accepted.

## Moving the hub here (from a TV, or from another hub)

On the old hub, show its pairing code (TV: Settings > Sync shows it while that TV is the hub). Then on this
machine:

```sh
sudo -u catseye python3 /opt/catseye-hub/catseye_hub.py move-from http://<old hub>:8765 --code 123456 \
  --self-url http://<this machine>:8765 --db /var/lib/catseye-hub/hub.db --key-file /etc/catseye-hub/hub.key
```

Everything is copied (profiles, lists, history, resume, teams, and the login pool, re-encrypted with this hub's
key). The old hub leaves a forwarding note, and TVs move over by themselves. Check with `status`: the record
count and fingerprint should match the old hub's.

## Other places to run it

- A computer that's usually on: `python3 catseye_hub.py serve --db ~/catseye/hub.db --key-file ~/.catseye-hub.key --mdns`
- A NAS or home server: `Dockerfile` (host networking, two volumes: data and key).

## Tests

```sh
cd hub && python3 -m unittest test_catseye_hub
```

Protocol: `../docs/hub-protocol.md`.
