# Setting up Cats Eye at a family member's house

About an hour. Bring a laptop, the hub hardware, and their Wi-Fi name and password.

## What to buy (names only)
- **Recommended:** Raspberry Pi 4 (2 GB) starter kit (case, power supply, microSD card).
- **Budget:** Raspberry Pi Zero 2 W with a power supply and a microSD card.
- Any computer that stays on, a NAS, or a Home Assistant box also works as the hub (see the setup page's "Choose your hub").

## Before the visit: prepare the SD card
1. On your laptop, open **Raspberry Pi Imager**.
2. Choose the device, then **Raspberry Pi OS Lite (64-bit)**, then the SD card.
3. In the settings (the gear, or "Edit settings"):
   - Hostname: `catseye-hub`
   - Username and a password you'll remember (write it down for them, kept privately)
   - **Wi-Fi:** their network name and password, and their country
   - **Services:** turn on SSH (password login is fine)
4. Write the card.

## At the house
1. Put the card in the Pi, plug it in near the router (Ethernet is best), and wait two minutes.
2. From your laptop on their Wi-Fi: `ssh <username>@catseye-hub.local`
3. Install the hub (a pinned release; the installer checks every file's checksum). The command below is for v1.37.0. For a
   newer release, use its tag from the project's releases page. Priority TV needs a 1.17 or newer hub.
   ```sh
   curl -fsSLO https://raw.githubusercontent.com/anthonyproctor/cats-eye/v1.37.0/hub/install.sh
   sudo bash install.sh
   ```
   It prints the hub address and how to get codes. For each TV: `sudo -u catseye python3 /opt/catseye-hub/catseye_hub.py code --db /var/lib/catseye-hub/hub.db --key-file /etc/catseye-hub/hub.key`
   (8 digits, 10 minutes, one use). Add `--admin` for the catseye tool on your laptop. Note the hub's fingerprint it prints.
4. Back up the key file to your laptop (it unlocks the stored logins):
   `sudo cat /etc/catseye-hub/hub.key | base64` and keep the text somewhere private.

## On each TV
1. Install **Downloader** from the TV's app store.
2. In Downloader, go to `anthonyproctor.github.io/apps` (https://anthonyproctor.github.io/apps) and choose Install. Allow installs from Downloader when asked.
3. Open Cats Eye. On the first TV, sign in with their provider details (or use "Sign in with your phone").
4. Settings > Hub and sync > **Open setup page on a laptop**. On their laptop, open the address shown.

## On their laptop (the setup page)
1. **Hub and sync:** pick the hub address (or type it) and a TV code from step 3. Pair. The hub fingerprint shown should match.
2. **Provider logins:** add each login the household uses. Test each one.
3. **Profiles:** one per person; a PIN only if they want one.
4. **Your Teams**, **OpenSubtitles** (optional), and **Lineup** (hide categories or languages they never watch).
5. On each other TV: open the setup page and pair with the same hub. Their lists follow them from TV to TV.

## Optional: remote help with Tailscale (only with their consent)
1. Ask first. Explain that it lets you reach the hub from your house to fix things, and that they can remove it any time.
2. On the Pi: `curl -fsSL https://tailscale.com/install.sh | sh` then `sudo tailscale up`, and sign in to an account they agree to.
3. The hub accepts Tailscale addresses (100.64.0.0/10), so you can open the hub's address over Tailscale from your laptop.
4. To remove it later: `sudo tailscale logout` and `sudo apt remove tailscale`.

## Before you leave
- [ ] Every TV shows "Synced ... with catseye-hub" in Settings.
- [ ] Two TVs playing at once each got a login (or the TV says which one is busy).
- [ ] Each person picks their profile on open.
- [ ] They know: if the Pi is unplugged, the TVs keep working and catch up when it's back.
