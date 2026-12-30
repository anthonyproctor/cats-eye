# Changelog

Notes from earlier versions, moved out of the README so it describes only the app as it is now. Older notes describe
features as they were then; some were cut in 1.17 (see that section). Each release's design notes are in
`docs/design/spec.md`.

## 1.51.0: fixes lists lost when a TV changes hubs, a PIN stays set, and Your Teams shows only your teams
- **Update every TV before you move one to another hub.** In 1.50.0, a TV that joined another home's hub and then came back could delete a person and all their lists on every TV at
  home. That no longer happens, and a TV that's away on 1.50.0 right now is safe to bring back once it has this version. It can't bring back lists that are already gone.
- When a TV comes back to a hub it was on before, what you added or took off while it was away comes along.
- A PIN no longer disappears when a TV that hadn't heard of it changes that person's color, name or picture. This works for PINs set on this version. **One made before is protected only once you set it again** (the setup page, Profiles).
- Until every TV has this version, an older one can still lose a PIN or bring an old one back. Check the PIN after changing a person on an older TV.
- Taking off or changing a PIN works on a TV whose clock is wrong.
- Your Teams no longer lists a show that only shares a team's name, like a kids' show called "Team Nuggets" or "Good Day Wisconsin". Games, pregame shows and team shows stay.
- When the TV wakes, last night's games are gone from Your Teams and Sports right away. A game isn't called LIVE until the scores have been checked.
- The side by side list shows the two teams and the channel, and leaves out games that are over.
- The PIN pad is solid, so what's behind it no longer shows through the keys, and it shows a long name whole.

## 1.50.0: plays away from home, and when the home hub is off
- A TV that gets its login from your home hub plays when it can't reach the hub, on a trip or with the hub off. It asks your TV service first whether the login is free. It used
  to play nothing until the hub answered.
- If somebody is watching on that login, it says so and doesn't start. It never stops the other screen.
- If your TV service doesn't say how many are watching, the TV asks you before it plays. Your yes ends when the hub is back, or after a few hours.
- Right after this TV played something, your service may still count it. The TV says "Checking your login…" and waits, instead of saying somebody else is watching.
- What you're watching when the hub goes off keeps playing, and when the hub is back it carries on with no break.
- A TV you've taken off the hub still can't play on the household's login.
- Two games at once still needs the hub.
- On another network, or after the hub has been out of reach, the hub has to prove it's yours before it's sent what you watch.
- A TV with very long lists gets all of them to the hub. Past about a thousand waiting changes the hub refused them every time, and nothing from that TV reached it.
- Joining a hub no longer lets old data win: where you stopped yesterday on one TV isn't replaced by where you stopped months ago on the one that joins.
- On Android 17, a new TV no longer shows "Choose a device to connect" before you've said there are more TVs.
- The guide is there in the morning when a channel was left on all night and your provider's listings end at midnight.
- On "Who's watching?", going back while a Home is loading leaves a name highlighted.
- Picking the person who's already in use opens their Home sooner after the app starts.

## 1.49.2: finished games leave Your Teams, and small fixes
- The guide keeps itself up to date when the app is left running for days. It could run out and say "No guide information". It's fetched
  again about every 12 hours while the app is in front, and not while something plays unless it's about to run out.
- A guide left open for hours goes back to now, and Settings says how old the guide really is.
- While a page is loading it says so, with a spinner. After you picked your name, Home said "Nothing here yet." until its rows came; now it's "Loading Sam's Home…"
  from the press on, with your name. A page that really is empty says what will show up there, or why it couldn't load.
- Your Teams on Home and Live no longer says LIVE on a game that's over. The game leaves the row once your picture has reached the end, and
  the card doesn't give the result away before that. The Sports list still has it, as a REPLAY. If you were on that card, focus moves to the next one.
- The score on those cards waits for your picture, like the other scores. Until it's due, the card says what's on.
- A game that hasn't started says "IN 24 MIN" there, not LIVE.
- "No event today", "Next event" and the like are no longer listed or counted as sports on now.
- A playoff game listed as "TBA at Broncos", before the other team is known, is in Your Teams and the Sports list.
- In the Sports list, focus stays on the filter you press. It used to jump down to the first card.
- In Grid and List, when the title you're on moves in its row and later goes, focus goes to its neighbor. It could go to a title further along.
- If you change episode while it says "Reconnecting…", the new one starts at its own place, not the old one's.
- A paused movie or episode stays paused when the connection drops and comes back.
- OK on the error card works when the provider has put a shorter file there.
- A copy of a movie that's a hair shorter on one of the provider's servers plays. It used to be refused.

## 1.49.1: reruns are no longer shown as live, and movies pick themselves back up
- A soccer or men's college basketball game that isn't on now is no longer in Other games. A match from yesterday, or this morning's shown
  again tonight, had a card as if it were live. If the scores can't be reached, those games are listed by title as before.
- The Sports list goes by the same rule: a rerun says REPLAY, not LIVE, and comes after everything that's on. Home's and Live's sports rows leave
  out the ones already known. Cards keep their places while the list is open.
- Old fight nights (UFC and Bellator go by their number), past seasons ("24/25") and "Hlts" are out too. The channel you're on keeps its card.
- A card says whose number it is: "Bellator MMA 298: Storley vs. Ward", not "298: Storley vs. Ward".
- Closing Other games and opening it again right away no longer leaves soccer and college basketball without scores for a minute.
- RedZone is in the row only when it airs: regular season Sundays, 1:00 to 8:30 PM Eastern. Some guides list it all week. If you're
  on it, its card stays, and Up and Down still go from game to game.
- More games have their score when the guide and ESPN use different names for a team ("Connecticut" and UConn, "Sheff Wed").
- A movie or episode that stopped because the provider's server briefly said part of the file wasn't there now carries on by itself, from
  the same spot with the same sound and subtitles. Most of the time you won't see it; if it takes longer, it says "Reconnecting…" for a few
  seconds. Back still leaves at once.
- If it can't get going again it stops and shows the message, and OK tries again from where you were. The message no longer says the title
  isn't available.
- A movie or episode no longer freezes, or counts as watched, because one of the provider's servers had only part of it. It's asked for again.
- The same trouble in the last seconds of a movie or episode counts as the end.
- The problem log says which part of the file was asked for and how long the file is.

## 1.49.0: Other games, every sport
- Every score in Other games shows as soon as it's due. Some cards had one and others didn't until the list was next refreshed. Cards still
  waiting all say "Score soon".
- A score from when you first tuned in is never shown as the current one.
- RedZone and NFL Network are in the row while NFL games are on, if you have them. RedZone is there only when it's on.
- Other sports on now have cards too: soccer and men's college basketball with live scores, the rest with the sport and the title. No talk
  shows, replays or highlights, and at most 10 of them.
- After your teams, the sport you're watching comes first. The cards stay where they are while the row is open.
- Up and Down go from game to game in the five leagues, RedZone included. On any other card they change channels in the order of the row.
- A game that ends stays in the row until the TV gets there too.
- Watch side by side lists all of these too.

## 1.48.1: new shows save
- A movie, show or channel the provider had just added could be watched, but not saved until the app was opened again: + did nothing, and
  Home showed it as "Not on this service". It saves right away now. Anything already saved that way comes back by itself.
- A title the provider lists twice shows its check mark on both.

## 1.48.0: settings that do what they say
Settings and buttons that said they did something and didn't.

People and joining a hub
- When you join a home hub and match this TV's profile to someone there, the TV goes on as that person, with everything the profile
  had. It used to stay on the old profile, with empty lists. If they have a PIN, it's asked first.
- If the person watching is removed, "Who's watching?" opens (after what's playing ends). It used to carry on as nobody.
- If things were added on this TV under someone who'd been removed, it asks once whether to add them to the person you pick. Nothing
  moves unless you say Add. If you leave them, they're kept.
- Back on "Who's watching?" goes to the screen you came from. It used to leave the app.
- Set-up guide, Add people: once you pick someone, the guide goes on.
- Use my home hub on the sign-in screen signs you in after the question about profiles. It used to stop there.

Grid, List and search
- In Grid and List, closing Hold OK, the View panel, a title's page, the player or the profile menu goes back to the card you were on.
  On a real TV it could go to the first card, or up to the tabs.
- Search shows its best match first as you type. The row kept its place from the letters before, so "espn 2" showed ESPN+ 20.

Home and looks
- Settings > Home rows lists only rows that can be on Home. New Episodes, Because You Watched, Top Rated, Genre and
  Favorite Channels left Home in 1.22.2; one you've pinned stays.
- Hide works on a pinned row: it unpins it too.
- Reset Home is one button. It asks first, then puts back the order, hidden rows and pins. Your Teams and your custom rows stay.
- Picking an accent color works after a setup file that has a color.

Hiding
- A section you show by hand stays shown with English only on. Settings > Hidden lists English only too, with Show.
- Save lineup on the setup page no longer makes English only permanent. If you saved it there with English only on before this
  update, those sections are still hidden by name: untick them on that page, or press Show everything on the TV.

Setup page, backup and hub
- A backup from the TV that's the hub includes its logins, still only under a passphrase. A TV that uses another hub never has them, so
  the box is off there and says why. A wrong passphrase says so.
- Stop syncing on the hub TV keeps its logins on that TV's list. If a TV stopped being the hub before this update, the logins it
  had from the first time it was the hub come back to its list. Logins added after it became the hub a second time stay stored
  and show when it's the hub again, and so do logins another TV shared that nobody approved.
- New on the setup page: Remove PIN.
- Removing the custom setup shows on the TV right away, and Export current always gives you a full file.
- The TV's name saved on the setup page reaches your hub.
- A TMDB key your hub hands out says so, instead of offering a Remove that doesn't last.
- Check now always answers: a new version, nothing newer, or it couldn't check.
- "Not in your library" shows its titles again.
- A saved title your service doesn't have offers only Remove.

Watching
- A reminder's channel is the one that plays. If it had the same place in its list as the one you were watching, only the
  name changed. It also ends side by side. A reminder for the channel you're on doesn't start it over.
- Reminders for Formula 1 sessions find the channel.
- Side by side: a favorite as the second game steps through your favorites, Turn off Game Companion turns it off,
  the menu no longer has the same thing twice, and the sound message doesn't cover it.
- If this TV can't decode the picture, OK opens it in another player, when you have one. The message says so, and Hold OK has Try again.
- The sleep timer goes from 90 to End of episode or Off. It could start over at 15.
- Guide as Home has "Guide off by an hour?" in its menu, and its small picture follows your audio and subtitle settings.
- After you pause a highlight, the next one plays.

Game Companion
- While scores wait for the picture, so do the betting lines, the clock, the quarter and Final, in RedZone and "Which game?" too.
- RedZone opens the panel by itself only with "Always for any sports", and never with Chip only.
- A panel you close stays closed when the guide updates.
- College football highlights no longer say they're the NFL's.

## 1.47.0: small fixes
- Grid and List work. On Home, Movies, Shows or Live, hold OK on a card, pick "Jump to a row, view…", then Show as. They used to do
  nothing on pages with the big picture at the top. Hold OK, Back and Up work as they do in rows, and you come back to the title you left. Rows
  are still the default and look the same.
- That menu lists only what does something on the page you're on. Card size now changes channel cards too, and Sort covers the
  rows for each streaming service.
- Rename a person on the TV: there's a Rename button beside Avatar on "Who's watching?". If they have a PIN, it asks for that first. The new
  name shows up on your other TVs too when you have a home hub.
- Subtitles with an API key and no login: if OpenSubtitles turns down a download, Cats Eye waits a moment and tries once more
  before it says you need a login. A try that didn't work doesn't count against the day's downloads.
- Search puts the channel you typed first: "cnn" starts with CNN, not CNN International, and "espn 2" starts with ESPN 2 HD, not
  ESPN+ 23. Your favorites that match come next. A movie or show with exactly that title comes first too.

## 1.46.0: betting is your choice
- The phone pages (sign-in, subtitles, Bring your favorites) no longer say "Bad request" in Chrome after a pause of more than
  10 seconds, and spare connections a browser keeps open can't hold up the page. The TV's setup page got the same fix.
- The TV's screen saver no longer starts while you're watching. It still comes on when you pause, when a show is over, or when
  nothing has played for 10 minutes.
- New: Settings > Sports and scores > Betting on this TV, Off or Lines. Off hides the Bets tab, the spreads, totals and
  moneylines in the Game Companion (both views and its strip), and bets from a home hub, which it stops asking for.
- A new install starts with betting off. The set-up guide asks once, "Do you want betting on this TV?", right after the
  extras; skipping it leaves it off. It's this TV's own choice, also on a home hub.
- A TV that was already set up keeps its betting lines, with no question.
- No teams are followed until you pick some. Cats Eye used to start with seven already picked, so a TV without a home hub that
  never picked any follows none after this update. Teams you picked or changed stay, and so do a home hub's. Until then,
  Coming Up has one card, "Pick your teams", that opens the list.
- Bring your favorites takes movies and shows too, into My Movies and My Shows, in the order you give: a second box on the
  phone page, or pick them on the TV. "&" or "and", capitals and punctuation don't matter. A title that's both a movie and a
  show, has several years, or was cut short with "..." asks; nothing is ever added on a guess. One Undo takes back everything.
  For a TV that's already set up there's a button in Settings > Profiles and account.
- A show added to My Shows starts from today: a long show you had watched one episode of no longer says "116 new".
- The strip under the game is about the game on a TV without fantasy: who plays, when and where before it; the last score or
  play and the leaders during; the final leaders after. Left and Right open Around the league, the other games on now or
  later today with your teams first. TVs with fantasy get that page too, after their own. Scores there wait the same delay
  as the game's.
- A TV without a home hub no longer hears about fantasy (or Kalshi), which need one.
- ESPN's win probability chart and fantasy's chance to win stay: they're forecasts, not prices.
- Names and other household details are out of the comments, docs and test data, and the release check refuses them.

## 1.45.0: bring your favorites
- Coming from another TV app? Type or paste the channels you watch on your phone, or pick them on the TV, and Cats Eye
  finds them in your own channels and adds them to Favorite Channels in that order. It's a step in the set-up guide
  (skip it and it never asks again) and in Settings > Live TV and guide.
- Names don't have to be exact: "espn2", "US: ESPN 2 HD" and "209 ESPN 2" are the same channel. When it isn't sure (a
  local NBC, HBO East or West, a misspelling) it asks. "AMC" and "AMC (USA)" side by side count as one channel. You check the list before anything is added, and Undo takes it back.
- Android doesn't let one app read another's favorites, so this works from names only. They stay in your home.
- A favorite or a recently watched channel now opens the channel you saved. When several channels had nearly the same
  name (two local NBC stations, or ESPN listed twice), it could open a different one of them. So a favorite you already
  have may open another channel than it did before: the one you picked.
- Moving a favorite keeps the others in place even if your TV service changed its guide since you saved them.
- The set-up guide shows which button has focus on screens with only one ("Next" looked unselected).
- A show you've watched all of loses its check mark when a new episode comes out, if it's in My List. The check used to
  stay until you opened the show.
- README: which devices work.

## 1.44.0: college games find their channel
- A college game is matched to its channel by the school's full name too. ESPN shortens some ("Purdue FW") where the guide
  doesn't ("Purdue Fort Wayne"), so Coming Up said "Not on your channels" while Big Ten Network had the game on.
- Sports files a game under its own league whatever its channel is called: a college football game on a channel named
  "AHL" was under NHL.
- The hub's status line on the streams page follows the hub while the page is open.

## 1.43.0: a quicker pregame choice
- OK on a game that starts soon finds its channel faster on a big channel list, and reads the league's schedule only when
  there's a channel to offer. Moving to another game while it looks no longer opens the first game's choice there; with
  no channel found, the reminder is still set.
- USA Network counts as a US channel even when it isn't filed under a US section, so its games offer the channel too.
- The NFL stays "in season" on the days between Monday night and Thursday. Its tile read "Starts Jan 13" and it moved to
  the end of the Leagues row on those days.
- The reminder panel is solid, so the page behind it no longer shows through.

## 1.42.0: go to the channel for pregame
- OK on a game that starts within 6 hours asks "Go to channel now" or "Set a reminder" (owner, 12/21: "a lot
  of the time we want to watch pregame"). On league pages, Coming Up, the Fantasy lineup and F1 sessions. Go has focus
  first; Back closes it and the game keeps focus. A game further out, or one no channel is found for, sets the reminder
  with one press as before.
- The channel: the one whose guide names both teams at the start, else the one named exactly as the network ESPN lists
  (never one with another game on then), the best of its feeds.
- The "full video isn't up yet" line on a finished game shows for about 2 hours after the end instead of 4.

## 1.41.0: scores, game pages and highlights on the NFL page
- NFL and college football pages: the week's games stay on the Schedule after they start. Live: the score, LIVE, the
  quarter and clock ("Q3 4:12", "Halftime", "OT 1:20"), refreshed on the sports minute. Final: both scores, the winner
  in bold and "Final" or "Final/OT". The list runs your teams, then Live now, This week (upcoming) and Final (latest
  first). Other leagues' pages are unchanged.
- OK on a live or final game opens its page: the score with records, team stats side by side (total yards, passing,
  rushing, turnovers, 3rd down, time of possession, penalties), each team's passing, rushing and receiving leader, the
  line score by quarter and every scoring play under its quarter. Live games add who has the ball, down and distance and
  the last play, and read ESPN's summary again about every minute. Up and Down step through the sections; Back returns
  to the same game on the list. Hold OK on a live game in the list still tunes it, and the page has "Watch on <channel>"
  while it's on one of yours.
- Highlights lead with ONE big tile (owner, 12/20: "5 ... small highlights ... id rather see one
  big highlight"). A finished game: ESPN's own recap when one of its clips is titled as one ("...: Game Highlights",
  "Recap"), played in the app; else "Full highlights on YouTube", a YouTube search for the NFL's own full-game video
  ("Dolphins vs Packers Game Highlights Week 15 2026"); within about 4 hours of the
  game's end (start plus 3.5 h) the tile says "The NFL usually posts the full video a few hours after the game.". ESPN's short clips (usually scoring plays
  of about 20 seconds; on 12/20 only Seahawks at Eagles had a recap among them) sit under it as "More clips (N)". A
  live game has no recap yet: its clips are "In-progress clips (N)". Clips play in Cats Eye's own player, captions off: OK pauses, Left and Right skip 10 s, Down and Up step clip to clip, Back returns to the game page. The clips
  stream from ESPN's two public clip hosts with no sign-in; nothing is downloaded or kept. YouTube shows only
  for a finished game: a live game keeps Watch on the channel as its action (no API key, no video lookup).
- Shipped together on purpose: this release bundles the clip hosts (a network change) with the screen work, which the
  release rules normally split; the owner OK'd the bundle and the two hosts on 2026-12-20.
- Network: two new https-only hosts for the clips (`cmp-espn.media.dssott.com`, `espnmedia-cdn.akamaized.net`), see
  SECURITY.md. The hub is unchanged.

## 1.40.1: Around the league up front on a bye, reorder favorites, and the hub's avahi ad
- Fantasy, Matchup: with no opponent this week (a bye, or no game) Around the league comes first, above "Your team
  (bye week)" and their lineup. On a bye the list sat below the whole lineup and bench, off
  screen. With a matchup, a muted line under the score says "Around the league: 5 games below" (or "2 live"); OK or Down
  on it goes to the first game. Down from the pills still lands on their first player, and Up from there reaches the line.
- Home and Live: hold OK on a channel in Favorite Channels for Move left, Move right and Move to front. The order is
  saved per profile in one synced record, so every TV in the house shows it; a new favorite joins at the end, and a
  favorite this TV's provider doesn't carry keeps its place in the saved order. The Live guide's Favorites filter is
  now one "Favorites" section in that order (it was split by the provider's sections), and "Your channels" follows it.
- **Hub release too.** The avahi ad the hub install adds (`/etc/avahi/services/catseye-hub.service`) now carries the
  same `hub_id` as the hub's own ad, so a TV sorts it first instead of treating it as an unknown hub. `install.sh` still
  checks the shipped `catseye-hub.avahi.service` against its checksum, then adds the id from the new
  `catseye_hub.py hub-id` (it reads the database without writing; a first install makes the database there, as the first
  start would). A bad or missing id installs the ad as before, with a note. The avahi ad stays rather than going away:
  avahi answers the Pi's address lookups properly, and on 12/19 it was the ad that resolved. Rerun `install.sh` to
  update; `hub_version` is 1.40.1. TVs from 1.39.2 already cope with either ad, so the hub and TVs can update in any order.

## 1.40.0: Around the league, and the season's end
- Fantasy, Matchup: under their own matchup (first and unchanged), "Around the league" lists every other game this week
  with both teams, live scores and the projection. Games in progress come first, then the rest. OK opens a game's
  two starting lineups, read-only, in the same layout as the viewer's own; Back returns to their matchup on that game.
- Playoffs: rounds are labeled (Quarterfinal, Semifinal, Final, Consolation). Once they're eliminated their card says so
  and the playoff games lead Around the league.
- Season over: a final card (champion, their final place and record, points for and against) above the final
  standings, until ESPN rolls the league over. Then: "Draft: <date>" when next season's league has one, else "See
  you next season".
- The Full view's strip drops the fantasy line (and the "No fantasy matchup" note) during NFL games when there's no
  active matchup.
- If the league's scores can't be read, the list says "League scores unavailable" and their own matchup stays.
- Hub: the fetcher's one boxscore call now covers the whole period (same call count and cadence) and writes
  around.json beside league.json; the hub sends it as `around`. An old hub or fetcher just means no list.

## 1.39.2: finding the hub when two ads answer
- A TV that sees two ads for the same hub (12/19 on the living room Shield: the hub's own and the one the hub install
  adds through avahi) finds the hub again. 1.39.1 asked about both at once; Android 11 turned the hub's own ad away
  as busy and 1.39.1 never asked again, and it dropped the avahi ad because that ad has no hub id. Now the TV asks
  about one at a time, asks again when Android says it's busy, moves on from one that never answers, and keeps an ad
  with no hub id, so recovery finds the hub inside its 5 s.
- An ad that gives a host name and no address is looked up. Only home-network addresses are used, as before.
- A hub that comes back at a new address under the same name is learned again.
- When the network search turns up nothing, the TV also tries up to two addresses where its hub has been, or that its
  hub sent it, after the network has had a moment to answer. A fresh answer from the network always goes first, and
  each address has to prove it holds this TV's key before it's used.
- The hub is unchanged: a 1.39.1 hub works with this TV app. A later hub release should add the hub id to its avahi ad.

## 1.39.1: finding the hub again, done right
- When the TV finds its hub at a new address after the old one went quiet, it now keeps that hub's new keys. A hub
  moved to another machine keeps working for adding logins and other sealed changes, and Settings shows its fingerprint.
- A hub that's only slow (one answer past a few seconds) no longer fails the play: the TV waits up to 8 s for a lease,
  and when no other hub answers on the network it checks the saved address again and asks once more.
- A search for the hub tries at most 4 addresses and stops at its deadline, so dead or made-up hubs on the network
  can't hold a play for long.
- Only the lease, hello and prove calls use the short waits; the lease's heartbeat, claim and release are back to the
  normal ones.
- A hub that answers and says no (this TV isn't paired any more) is told plainly, with no search first.
- **This is a hub release too.** A TV that gave up waiting for a lease asks again with the same ask id, and a 1.39.1
  hub hands back the lease the first ask was granted, instead of a second login, "in use" by that same TV, or its
  device limit. Update the hub with the installer (`install.sh` names v1.39.1 and its new checksums). A 1.39 hub
  ignores the ask id and works as before. A priority TV asking again waits on the same handover; it never bumps a
  second TV.
- A TV whose old hub says it moved (a signed forwarding note) follows it when signing in through the hub, instead of
  saying the hub turned it away.
- Checking the saved hub again (at start, and after a failed play) keeps a new hub's keys at the same address; a search
  that finishes after the TV left or re-paired its hub writes nothing; and the saved address is checked while the
  search runs, not after it.

## 1.39: the first-run guide (screens only)
- If the hub's saved address stops answering (an old forwarder that accepts and then goes quiet), the TV gives up on it in about 4 s, finds the hub on the network, checks it holds this TV's key, and plays from there. It also checks the hub as the app starts, so the first play doesn't wait on a dead address.
- A fresh TV opens a short guide: is this the only TV, a name for it, the home hub (join with the 8-digit code, or
  make this TV the hub), the household PIN and logins where they apply, who's watching, the main TV, a few extras, and
  a Done list that says where every skipped thing lives. Reopen it from Settings > Profiles and account > Set-up guide,
  or Settings > Hub and sync > Set up more TVs. Nothing is cleared when it's reopened.
- Every setup error is in plain words with a next step; no raw code reaches the screen, and nothing says "Shield".
- Sign-in keeps what was typed after an error, Down from Password goes to Sign in, and Done on Password signs in.
- A TV joined to a hub with no logins says so after a restart, with Try again and Add a login.
- Skip intro is explained in the guide and in Settings > Playback (chapter markers and shows you've skipped before).
- Built-in TV hubs stay without a household PIN (decided in 1.39).
- Settings > Hub and sync keeps focus in the row after This TV is the hub or Stop syncing, and the household logins
  list fits the screen.
- Before typing a hub's code, the guide shows the hub's name and key fingerprint. Hub names from the network are cleaned
  and capped, every hub found is listed, and one you turned down is never picked for you.
- A login from the household's hub is never shown in the sign-in form, and the password is never kept in saved state.
  PINs and passwords typed in the guide clear when sent, skipped or left.
- A TV that has signed in once doesn't see the first-run guide again after signing out (Settings > Set-up guide opens it).
- Sign out sticks on a TV joined to a hub: it doesn't sign back in with the household login at the next start until you
  choose Use my home hub (or sign in another way).
- Adding a login in the guide tries it once with your TV service and says how it went.
- Review fixes: three hub answers that used to show a general error now have their own words: a login the hub
  couldn't take, a login name another TV already used, and a hub showing a code for something else. An old hub error
  clears when you sign in by typing or sign out. Next can't be pressed twice while a step is working.
- Hub names from the network keep only ASCII letters, digits, spaces and ' - ., at most 32 characters, so a
  look-alike name can't pass for your hub. A name with nothing left shows as "Cats Eye hub".
- **The hub didn't change in 1.39.** Only the installer's pinned tag moved to v1.39.0, so a 1.38 hub works with 1.39
  TVs. A TV that finds a hub older than 1.38 says "Your hub needs an update first."

## 1.38: household setup security (pairing and PIN, shipped alone)
- The hub installer ends a first install with a one-time setup code (`catseye_hub.py code --setup`). The TV that pairs
  with it may make the household PIN once, within an hour, while none exists. Every PIN change ends that right.
- A TV that knows the PIN can show a one-time code to add another TV (role device only, 10 minutes, sent encrypted).
- `catseye devices remove` takes a TV off the hub; `catseye_hub.py pin-reset` clears a forgotten PIN on the hub.
- Phone sign-in shows a short address to type, `http://<ip>:<port>/s/<6 characters>`, beside the QR. The QR keeps its
  128-bit link; the short code is its own one-time code from 32 symbols, with the same limits (one use, 5 minutes,
  10 wrong tries close it, home network only). Case and the look-alikes O, I and L are forgiven when typed.
- A TV's built-in hub has no household PIN, so any TV paired with it can add or change the household's logins. A
  household PIN needs a Raspberry Pi or computer hub. The hub TV's Settings say this in those words. Whether built-in
  hubs get a PIN is decided in 1.39.
- On a TV that is the hub, **New code** in Settings > Hub and sync reopens pairing after too many wrong codes (the
  built-in hub's `catseye_hub.py code`).
- Pairing limits: one address can have only 2 pairing tries going at a time, and a try not finished within 2 minutes
  counts as a wrong guess. Twenty wrong guesses in an hour still close pairing until a new code is made.
- **Sign in screen:** "Use my home hub" (under "Have a hub already?") joins a hub with a setup code, an Add a TV code
  or a `catseye_hub.py code`, and signs in with the hub's logins.
- `catseye_hub.py pin-reset` removes a forgotten PIN on the hub; then `code --setup` or `catseye settings admin-pin`
  makes a new one.
- **Update the hub too.** All of this needs the 1.38 hub. Rerun `install.sh` from the v1.38.0 tag (its REF says
  v1.38.0); the data, devices and logins stay.
- A household PIN sent outside the seal is refused (`seal_required`), and "Save name" against a hub without the
  rename route says so in plain words; no raw hub code reaches the screen.
- A TV names itself on the hub; the hub's default name is "Cats Eye hub" (`install.sh --name` sets another).
- Joining a hub no longer pushes this TV's own profiles into the household: an empty one (the "Me" made at first
  sign-in) is dropped, and any other is matched to a household profile you pick. Nothing syncs until you answer.
- The hub refuses a full pairing queue (429) instead of dropping a TV's pairing, and its routes are an allowlist per
  role, ready for the 1.40 helper role (which can never lease, read keys or secrets, or approve an invite).

## 1.37: Look around first
- **Look around first** on the sign in screen opens a preview with made-up channels, shows, movies and one made-up
  live game, in the release app too. You don't need a TV service login. The pill at the top right says "Preview: made
  up". **Sign in**, in Settings or the profile menu, goes back to the sign in screen.
- The preview runs in a process of its own and makes no network calls. It has no hub, sets no reminders or
  notifications, doesn't touch the TV's Play Next row and doesn't check for updates. Its files and settings are wiped
  when you leave it and at every start.
- A TV that is itself the home hub doesn't show the button. Opening the preview restarts the app, and that would take
  the hub off the network for the whole house.
- Typing `demo` or `demo-public` as the server in a release build still does nothing special. Those stay in debug
  builds.
- `scripts/release.sh` checks the preview's art, logos and clips in the APK against a list of hashes, and checks the
  code for debug-only names.
- The hub files are the same as 1.36, so the hub doesn't need an update. The installer names v1.37.0.
- Docs: the README and hub README were checked against the app. Skip intro is described as it works now (chapters
  and learned skips, no hub). The install page address is given in full. The permission list is complete. The custom
  setup file lists the layouts that still exist (`look`, `guide`).

## 1.36: two games side by side
- While a live channel plays, hold OK and choose **Watch side by side**, then a second channel. The two games play
  as two equal tiles. Left and Right pick which one you hear, and Play/Pause swaps them. Opening the Game Companion
  turns the layout into an L: the game you hear big, the companion beside and under it, the other game in the corner.
- The second game uses a second login from the home hub (a 1.35 or newer hub), never this TV's own sign-in, so the first game has
  to be on a hub login too. A TV that is itself the hub can't start a second game. Without a hub, or with no second login free for the same provider, the TV says so and stays on one game. A TV whose decoders
  can't play two at once says so and stays on one game too.
- Surround passthrough is off while two games play (Settings > Audio says so). It comes back with one game.
- After 4 hours with no key press the TV asks "Still watching both games?". OK keeps both; Back, or a minute with no
  answer, closes the other game, so two logins aren't held all night.
- Fixes in the same round: the League page shows its toasts (Reminder set, Not on your channels), and F1 constructor
  points show on Leaders and Standings.

## 1.36: the intro finder is removed
- Removed in 1.36, 2026-12-14, the owner's call: the 1.30 hub intro job (`serve --intro-job`, `catseye_intros.py`,
  `catseye_intro_job.py`) and the TV's use of the `intro/` records it wrote. It borrowed a household login, and on a
  one-stream plan it could take the only stream. Skip intro stays, from the file's own chapter markers and from what a
  TV learns from the viewer's own skips (1.28). A hub started with the old `--intro-job` flag says it's ignored and
  runs as usual; a hub database with old `intro/` records or the job's bookkeeping still opens (the bookkeeping is
  dropped, the records are left alone).

## 1.35: side by side, the hub part
- The hub side of two games at once, ready for the 1.36 screens. A TV may hold at most 2 leases. A priority TV can
  take a login for its second game, but a second-game takeover never bumps the same TV twice within 5 minutes. The second game's login only ever comes from the hub, and the TV checks that it can decode two videos
  before it asks.
- No new screens on the TV in this release. Update the hub with the TVs to get side by side in 1.36.

## 1.34.2: a title that won't play no longer blames another device
- Movies and episodes: when a seek or reconnect (an MKV reading its index at the end of the file, a resume, a dropped
  connection) is refused for a moment by a one-stream provider still counting the old connection, the app closes it and
  tries the same spot again quietly (0.5, 1, 2, 3, 4 s) before it reaches the player as an error.
- "This account may be in use on another device" only when the account check shows every stream in use. A refusal with
  room left says "This title isn't available"; a check that failed says "This isn't playing right now". Right after
  this TV's own stream dropped, both players show "Reconnecting..." and check again for about 80 s first.
- Every refusal is logged under CatsEyeProblem with the player's error name, the HTTP status and the account check
  (status, streams in use of the plan's limit). No URLs or logins.

## 1.34.1: the Game Companion reaches Final on time
- The companion shows FINAL once the spoiler delay passes, in one game and side by side, instead of sitting on the last
  4th-quarter snapshot until the next score poll (10 minutes in Full, 5 in Compact). The panel now wakes when the
  delayed view next changes.

## 1.23: the sports round, and Bets is back
- The Game Companion's Bets tab is back: your open bets on this game, then your open bets on other live games, then
  this game's lines. The lines come from ESPN with no setup; open positions need the hub's feed with a read-only Kalshi
  key. This supersedes the 1.17 note below that Bets was cut.

## 1.17: what was cut and moved
- **Cut:** pause and rewind live TV, Multiview, search's "Elsewhere" and "Get the app", Bets (this is history: Bets came
  back in 1.23, see below), the classic layouts
  (Glass, Cinema, Hub, Classic; anyone on one moves to Cinematic), and the A to Z strip beside the Rows list.
- **Moved to Settings > Advanced:** stream info, picture in picture, per-channel buffer and decoder, Test feeds, the
  extra guide and logo source, and each streaming service's library coverage and "Not in your library" list.
- Notes below for older rounds describe those features as they were.

## Round 7 (1.7): sync, profiles and the home hub
- **Profiles.** "Who's watching?" on open (when more than one person uses the TV), with an optional PIN each. Favorite Channels, My Movies, My Shows, history and resume points belong to a person, not a login. The first time 1.7 runs, everything the TV had moves into the first profile.
- **Provider-neutral ids.** Saved items are kept by TMDB id, else IMDb id, else normalized title and year (episodes: show plus season and episode; channels: normalized name plus EPG id), so lists survive a change of provider. Anything the new provider lacks shows as "Not on this service".
- **Home hub.** One protocol (`docs/hub-protocol.md`), two runtimes: "This TV is the hub" inside the app, or `hub/catseye_hub.py` (Python and SQLite plus Debian's `python3-cryptography` from apt; a systemd unit and a Dockerfile) on a Raspberry Pi, computer or NAS. Last writer wins per item, deletes are kept as tombstones, devices work offline and catch up. Pairing uses an 8-digit code that never crosses the network; after that every request and answer is signed, so a TV only talks to the hub it paired with (protocol v3, see `SECURITY.md`). Home network and Tailscale addresses only. Sync only works while your hub device is on; if it's off, every TV keeps working and catches up later.
- **Login pool.** The household's provider logins live on the hub (encrypted at rest, key file kept apart) and are handed only to paired TVs. Each stream leases a free login. When none is free: "Both streams are in use (Living room)." Without a hub, a TV uses its own sign-in.
- **Setup page.** The TV shows an address and QR for a laptop page: logins (add, test, remove), profiles, OpenSubtitles, Your Teams, the hub (with a "Choose your hub" guide), backups, and Kalshi / ESPN fantasy placeholders.
- **Upgrading and moving your hub.** One TV to two to a Pi without losing anything: turning on a hub seeds it; a second TV's data merges in (lists are unions, history and resume keep the latest, profiles match by name and ask when unsure); "Move hub here" copies everything (logins re-encrypted) and TVs follow; backups export one file and import by merging. Details in `docs/hub-protocol.md` and on the setup page.
- **Fire TV and Light mode.** Fire TV remote keys (Menu, play/pause, rewind and fast-forward). Light mode is picked automatically on low-RAM devices (simpler motion, smaller images) and can be overridden in Settings; About shows "Performance: Light (automatic)".
- **Faster search, and voice.** Search uses an index built once after the catalog loads and runs off the main thread after a short pause, so key presses echo right away. A Voice button uses the system speech recognizer (no microphone permission in Cats Eye). Searches handed over by the system (SEARCH intent) open Search with the words filled in.
- **New episodes.** Shows in My Shows are checked about every 6 hours (spread out; one TV's check covers the house). New ones show as "2 new" on the show's card, a New Episodes row on Home, a banner when you open the app, and NEW marks on the show page, where Play starts at the first new one.

## Round 6 (1.6): subtitles
- **Missing subtitles from OpenSubtitles.** When a movie or episode has no subtitle track in the wanted language, Cats Eye searches OpenSubtitles (TMDB or IMDb id from the provider's info, else title and year; episodes by show id, season and episode; plus a file-hash match when the server allows range requests), ranks results (hash match, trusted uploader, downloads), downloads the best SRT, caches it per title and language, and sideloads it into Media3. It never downloads the same file twice. The picker's "Online subtitles" lists the top 5 to switch between.
- **Settings > Subtitles:** API key, optional OpenSubtitles username and password (typed, or sent from a phone through the same one-time LAN page as sign-in), languages, auto-fetch, and when subtitles turn on (never, always, only foreign audio). Downloads are counted per UTC day against the 100-a-day limit, with a clear message when they run out.
- **Live closed captions:** CEA-608 (CC1) and CEA-708 are declared for live MPEG-TS, and the live picker has a Captions section.
- **Style:** size (4 steps), color, background box and opacity, edge, and position, with a live preview drawn by the real subtitle view.
- **Sync nudge:** plus or minus 0.5 s from the picker for online subtitles, remembered per movie or show.
- **Smart defaults:** per-show memory wins; otherwise the household choice. "Off" still shows forced tracks (signs and foreign lines) in the audio's language.
- Never in the repo or the app: the API key, login or token. They're typed on the TV and stay in the app's private storage.

## Round 5 (1.5)
- **On-screen keyboard.** Sign-in and Search use Cats Eye's own D-pad keyboard instead of the system one: letters, digits, a symbols page, shift and caps, backspace, clear, space, Next or Done, and shortcut keys for `http://`, `.com`, `.net` and `:8080`. Passwords show as dots with a Show key. "Use system keyboard" (and Settings > Keyboard) switches back.
- **Sign in with your phone.** The sign-in screen shows a QR code and a URL. While that screen is open, the TV runs a tiny web server on its Wi-Fi or Ethernet address only, at `/s/<128-bit one-time token>`. The phone page posts server, username and password; the TV signs in and the phone shows the result. The code works once, for 5 minutes, only from private (home network) addresses, with rate limits; the server stops on sign-in, on expiry, or when you leave the screen or the app. Nothing is logged. The QR code comes from a small built-in encoder (`QrCode.kt`), no library.

## Round 4
- **Catch-up TV** on channels with an archive: replay past programmes from the guide (marked ↺), or Start over on the current one.
- **Channel numbers** from remote digits or an on-screen pad, and **Last channel** on Right.
- **My List** for movies and shows, separate from Favorite Channels.

## Round 3 (launch readiness)
- **Instant start.** The catalog (live, movies, series and categories) is saved to the app's private storage. Cats Eye opens straight from it, then refreshes in the background, and a quiet "Updated" appears in the top bar. The first run shows a progress screen.
- **Movie and episode player.** A scrub bar with elapsed and remaining time. Left and Right skip 10 s, and holding speeds up to 30 s, then 60 s. OK plays and pauses. A Next episode card with a 10 s countdown you can cancel.
- **Audio and subtitles.** Hold OK, Down or Menu opens the track picker. English audio and subtitles off by default, and the last pick is remembered by language.
- **Clear errors** for a wrong login, an inactive account, a stream in use on another device, and a service that can't be reached. Each has a retry. The key map and error table are in `docs/design/spec.md`.
- **Back on Home** asks before leaving.
- **Debug rehearsal.** With server `demo`, the usernames `wrongpass`, `expired` and `offline` rehearse the sign-in errors. The Live tab's "Demo Tests" category rehearses the stream-in-use and unreachable errors.

## What it does (round 2)
Design notes and the sources behind them are in `docs/design/spec.md` (browse, details, tokens) and `docs/design/guide-spec.md` (the TV guide).

- **Sports first.** Home opens on live rows by league: NFL, NBA, NHL, MLB, UFC, PPV, ESPN+, then More Sports. After those come Continue Watching (movies and episodes with progress), favorite and recent channels, New Movies, and Recently Updated Shows.
- **Top tab bar.** Home, Live, Movies, Shows, Guide, Search, Settings, plus the clock. Back from any row jumps to the tab bar, Back on the bar goes Home, and Back on Home exits.
- **Billboard.** The top of each browse screen shows whatever is focused:
  - for a channel, its logo with now/next;
  - for a movie, the poster over a blurred poster wash, with year and rating;
  - for a show, its backdrop, plot and "Continue S2:E3".
- **Movies and Shows.** Poster rows: Continue Watching, New Releases or Recently Updated, every category, and genre rows for shows.
- **Detail pages.**
  - Movies have a full-bleed backdrop (or a large poster when the provider sends none), year, rating, plot from `get_vod_info`, Play or Resume plus Start over, and More like this.
  - Series get seasons and episodes from `get_series_info` and resume the right episode.
- **Playback.**
  - Live channels: `/live/{u}/{p}/{id}.ts`, with an `.m3u8` fallback.
  - Movies: `/movie/{u}/{p}/{id}.{ext}`.
  - Episodes: `/series/{u}/{p}/{id}.{ext}`.
  - Resume positions are saved every 10 s and on exit. Left and Right seek (10 s, then 30 s and 60 s while held), and OK pauses. When an episode ends, the next one starts.
- **Guide.**
  - Data comes from XMLTV (`xmltv.php`), parsed as a stream and matched on `epg_channel_id`. It's cached on disk and refreshed after 12 h, or from Settings > Update guide. Channels without XMLTV fall back to `get_short_epg`.
  - Rows without data show a quiet "No guide information" bar. This provider's guide is sparse, so the guide never carries the app.
  - Left in the player opens the guide.
- **Hold OK on anything** opens an options menu: Watch, Add to/Remove from Favorites, Show in Guide, Play from the beginning, Remove from Continue Watching.
- **Adult categories** are hidden everywhere until they're turned on in Settings behind a 4-digit PIN. Only a salted hash of the PIN is stored.
- **One connection.** The account allows one connection at a time, so there are no live previews. A preview would block the real stream.

### Round 1 demo notes
To get made-up channels, logos and guide data with no network, type `demo` as the server and press Sign in. The username and password can be left empty.
- Every demo channel plays a 6 second color-bar clip with a tone, made locally with ffmpeg and stored in `app/src/debug/res/raw/demo_ts.ts` as MPEG-TS.
- "Demo Broken Channel" fails on purpose to show the error screen.
- The demo logos are made-up PNGs in `app/src/debug/assets/demo_logos/`. Demo mode lives in `app/src/debug/`. Release builds compile the stub in `app/src/release/`, so they contain neither the demo channels nor the clip.
