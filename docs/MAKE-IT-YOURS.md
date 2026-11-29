# Make Cats Eye yours

You don't have to wait for our releases. Cats Eye is open source (MIT license), so you can change anything and run your own version. You don't need to be a programmer: Claude Code can make the changes for you.

## What you need
- A Mac or Windows computer.
- Android Studio (free, from developer.android.com/studio). Open it once and choose the Standard setup so it installs the Android SDK.
- Claude Code (claude.com/claude-code).
- Your TV device (NVIDIA Shield, Fire TV or Google TV) with developer options turned on (steps below).

## Steps
1. **Copy the code.** On GitHub, choose Fork, or run `git clone https://github.com/anthonyproctor/cats-eye`.
2. **Open Claude Code in that folder** and tell it what you want in plain words. Examples:
   - "Put my team's channels at the top of the home screen."
   - "Hide every category except English and Sports."
   - "Make the text bigger everywhere."
   - "Change the accent color to green."
   Claude reads `CLAUDE.md` first, so it knows how the app is built and the rules to keep.
3. **Make it your own app.** Ask Claude: "Give this my own app ID and help me make my own signing key." That lets your version install next to the official one, and keeps your updates working. Back up the signing key; if you lose it, updates won't install over your app.
4. **Build it.** Ask Claude to run the tests and build the release APK.
5. **Put it on your TV.**
   - Turn on developer options: on a Shield, Settings > Device Preferences > About, click Build 7 times, then turn on Network debugging. On a Fire TV, Settings > My Fire TV > About, click the device name 7 times, then turn on ADB debugging.
   - Ask Claude to install it with `adb connect <your TV's address>:5555` and `adb install -r`. Accept the prompt on the TV.
6. **Share it, if you want.** Publish the APK as a GitHub release and make your own install page (copy ours at github.com/anthonyproctor/apps). Friends install it with the Downloader app.

## Keep it safe
- Never put your TV service login, API keys or signing key in the code or on GitHub.
- Only install builds you made yourself or got from a source you trust.
- Cats Eye is a player only. You're responsible for the service you sign in to.
