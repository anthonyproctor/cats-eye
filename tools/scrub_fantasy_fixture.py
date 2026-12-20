#!/usr/bin/env python3
"""
Turns raw ESPN fantasy answers saved on this Mac (outside the repo) into fake test fixtures for the public repo (1.33).

    python3 tools/scrub_fantasy_fixture.py --raw DIR --out hub/fixtures/fantasy [--cookies FILE] [--keep-raw]

DIR holds the raw answers: status.json (mStatus), settings.json (mSettings), team.json (mTeam), boxscore.json
(mBoxscore, filtered to one team), roster.json (mRoster, forTeamId) and proteam.json (proTeamSchedules_wl). Any of
them may be missing; the ones there are scrubbed together so ids stay consistent between them.

- Only the fields the fetcher reads are kept. Members, owners, logos, draft, notification, outlook, ranking, finance and
  league-name fields are dropped by construction (each fixture is built new, field by field).
- Fantasy team names become "Sample One" to "Sample Twelve" (abbrev "SMP1"...), team ids 1 to N, player names
  "Sample Player N", player ids 9200001 and up, the league id 123456. D/ST keeps ESPN's public form (-16000 minus the
  NFL team id) and is named "<NFL abbrev> D/ST". NFL team ids, abbreviations, game ids and kickoffs stay real (public).
- It refuses to write anything if, in any output: a GUID in braces, the word espn_s2 or SWID, a member, owner,
  firstName or lastName key, a URL whose host isn't *.espncdn.com, the real league id, any cookie value (read from
  FILE, default ~/.config/espn-draft/config.json, never printed), or any real name it saw in the raw answers (team,
  member, player, league or division) survives.
- The raw answers are deleted after a successful run unless --keep-raw.
Nothing it reads is printed: only file names, counts and the kind of problem found.
"""
import argparse
import json
import os
import re
import sys
import urllib.parse

FAKE_LEAGUE = 123456
PLAYER_BASE = 9200000
NUMBERS = ("One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine", "Ten", "Eleven", "Twelve",
           "Thirteen", "Fourteen", "Fifteen", "Sixteen", "Seventeen", "Eighteen", "Nineteen", "Twenty")
NFL = {1: "ATL", 2: "BUF", 3: "CHI", 4: "CIN", 5: "CLE", 6: "DAL", 7: "DEN", 8: "DET", 9: "GB", 10: "TEN", 11: "IND", 12: "KC",
       13: "LV", 14: "LAR", 15: "MIA", 16: "MIN", 17: "NE", 18: "NO", 19: "NYG", 20: "NYJ", 21: "PHI", 22: "ARI", 23: "PIT",
       24: "LAC", 25: "SF", 26: "SEA", 27: "TB", 28: "WSH", 29: "CAR", 30: "JAX", 33: "BAL", 34: "HOU"}
OUT_NAMES = {"status": "status.json", "settings": "settings.json", "team": "team_standings.json", "boxscore": "boxscore_live.json",
             "roster": "roster.json", "proteam": "proteam_week.json"}
GUID = re.compile(r"\{?[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}\}?")
URL = re.compile(r"(?i)(?:https?:)?//([A-Za-z0-9.-]+)")
BANNED_KEYS = re.compile(r'"(members|owners|primaryOwner|firstName|lastName|displayName|logo|logoUrl|email)"\s*:')


class Refused(Exception):
    pass


def d(v):
    return v if isinstance(v, dict) else {}


def lst(v):
    return v if isinstance(v, list) else []


class Scrubber:
    def __init__(self, raw, cookie_values=(), league_id=None):
        self.raw = raw
        self.league_id = league_id
        self.secrets = set()  # (kind, text): what must not survive
        for v in cookie_values:
            self.add("cookie", v)
        if league_id:
            self.secrets.add(("league id", str(league_id)))
        team_ids, player_ids = set(), set()
        for kind, obj in raw.items():
            self.collect(obj, team_ids, player_ids)
        self.teams = {tid: i + 1 for i, tid in enumerate(sorted(team_ids))}
        self.players = {pid: PLAYER_BASE + i + 1 for i, pid in enumerate(sorted(p for p in player_ids if p > 0))}

    def add(self, kind, v):
        v = str(v or "").strip()
        # Not private: team defenses ("Chiefs D/ST", last name "D/ST") are public, and a fantasy team abbreviation that is
        # also an NFL abbreviation (public, and kept in the fixtures on purpose) can't point at anyone.
        if len(v) < 3 or v.upper().endswith("D/ST") or (kind == "name" and v.upper() in NFL.values()):
            return
        forms = {v, v.strip("{}"), urllib.parse.unquote(v), urllib.parse.quote(v, safe="")}
        for f in forms:
            if len(f) >= 3:
                self.secrets.add((kind, f.lower()))

    def collect(self, v, team_ids, player_ids, parent=""):
        """Every real name and id worth hiding, found anywhere in a raw answer."""
        if isinstance(v, dict):
            for k, x in v.items():
                if k in ("firstName", "lastName", "displayName", "fullName", "location", "nickname") and isinstance(x, str):
                    self.add("name", x)
                if k == "name" and isinstance(x, str) and parent not in ("proTeams",):
                    self.add("name", x)
                if k == "abbrev" and isinstance(x, str) and parent == "teams":
                    self.add("name", x)
                if k in ("teamId", "onTeamId") and type(x) is int and x > 0:
                    team_ids.add(x)
                if k == "playerId" and type(x) is int:
                    player_ids.add(x)
                self.collect(x, team_ids, player_ids, k if isinstance(x, list) else parent)
            if parent == "teams" and type(v.get("id")) is int:
                team_ids.add(v["id"])
            if parent == "members":
                self.add("member", v.get("id"))
        elif isinstance(v, list):
            for x in v:
                self.collect(x, team_ids, player_ids, parent)

    # ---- builders: each fixture is made new, field by field

    def team_id(self, v):
        return self.teams.get(v) if type(v) is int else None

    def player(self, pl, pid):
        pid2 = pid if pid < 0 else self.players.get(pid)
        name = "%s D/ST" % NFL.get(-16000 - pid, "NFL") if pid < 0 else "Sample Player %d" % (pid2 - PLAYER_BASE)
        out = {"id": pid2, "fullName": name, "proTeamId": pl.get("proTeamId"), "defaultPositionId": pl.get("defaultPositionId"),
               "stats": [{k: s.get(k) for k in ("scoringPeriodId", "statSourceId", "statSplitTypeId", "appliedTotal") if k in s}
                         for s in lst(pl.get("stats")) if isinstance(s, dict) and s.get("scoringPeriodId") != 0]}
        if "injuryStatus" in pl:
            out["injuryStatus"] = pl["injuryStatus"]
        return pid2, out

    def entry(self, e):
        pl = d(d(e.get("playerPoolEntry")).get("player"))
        pid = e.get("playerId") if type(e.get("playerId")) is int else pl.get("id")
        if type(pid) is not int or pid == 0:
            return None
        pid2, player = self.player(pl, pid)
        out = {"lineupSlotId": e.get("lineupSlotId"), "playerId": pid2, "playerPoolEntry": {"id": pid2, "player": player}}
        if "injuryStatus" in e:
            out["injuryStatus"] = e["injuryStatus"]
        return out

    def team(self, t, full):
        tid = self.team_id(t.get("id"))
        n = NUMBERS[tid - 1] if tid and tid <= len(NUMBERS) else str(tid)
        out = {"id": tid, "name": "Sample %s" % n, "abbrev": "SMP%d" % tid}
        o = d(d(t.get("record")).get("overall"))
        keep = ("wins", "losses", "ties", "pointsFor", "pointsAgainst", "streakType", "streakLength") if full else ("wins", "losses", "ties")
        out["record"] = {"overall": {k: o[k] for k in keep if k in o}}
        if full:
            for k in ("playoffSeed", "eliminated", "rankCalculatedFinal", "rankFinal"):  # 1.40: final places
                if k in t:
                    out[k] = t[k]
        return out

    def side(self, s):
        out = {k: s[k] for k in ("totalPoints", "totalPointsLive", "totalProjectedPoints", "totalProjectedPointsLive", "winProbability") if k in s}
        out["teamId"] = self.team_id(s.get("teamId"))
        entries = lst(d(s.get("rosterForCurrentScoringPeriod")).get("entries"))
        out["rosterForCurrentScoringPeriod"] = {"entries": [x for x in (self.entry(e) for e in entries if isinstance(e, dict)) if x]}
        return out

    def head(self, obj):
        st = d(obj.get("status"))
        out = {"id": FAKE_LEAGUE, "seasonId": obj.get("seasonId"), "scoringPeriodId": obj.get("scoringPeriodId")}
        if st:
            out["status"] = {k: st[k] for k in ("currentMatchupPeriod", "finalScoringPeriod", "firstScoringPeriod", "isActive", "latestScoringPeriod") if k in st}
        return out

    def build(self, kind, obj):
        if kind == "status":
            return self.head(obj)
        if kind == "settings":
            sch = d(d(obj.get("settings")).get("scheduleSettings"))
            return dict(self.head(obj), settings={"scheduleSettings": {k: sch[k] for k in ("matchupPeriodCount", "playoffTeamCount", "playoffMatchupPeriodLength") if k in sch}})
        if kind == "team":
            return dict(self.head(obj), teams=[self.team(t, True) for t in lst(obj.get("teams")) if isinstance(t, dict)])
        if kind == "boxscore":
            sched = []
            for m in lst(obj.get("schedule")):
                if not isinstance(m, dict):
                    continue
                x = {k: m[k] for k in ("id", "matchupPeriodId", "playoffTierType", "winner") if k in m}
                for k in ("home", "away"):
                    if isinstance(m.get(k), dict):
                        x[k] = self.side(m[k])
                sched.append(x)
            return dict(self.head(obj), teams=[self.team(t, False) for t in lst(obj.get("teams")) if isinstance(t, dict)], schedule=sched)
        if kind == "roster":
            teams = []
            for t in lst(obj.get("teams")):
                if isinstance(t, dict):
                    entries = lst(d(t.get("roster")).get("entries"))
                    teams.append({"id": self.team_id(t.get("id")), "roster": {"entries": [x for x in (self.entry(e) for e in entries if isinstance(e, dict)) if x]}})
            return dict(self.head(obj), teams=teams)
        if kind == "proteam":
            week = self.week
            pts = []
            for t in lst(d(obj.get("settings")).get("proTeams")):
                if not isinstance(t, dict) or type(t.get("id")) is not int:
                    continue
                by = d(t.get("proGamesByScoringPeriod"))
                keep = {k: [{f: g[f] for f in ("id", "date", "homeProTeamId", "awayProTeamId", "scoringPeriodId", "statsOfficial", "startTimeTBD") if f in g}
                            for g in lst(v) if isinstance(g, dict)]
                        for k, v in by.items() if k.isdigit() and week is not None and week <= int(k) <= week + 3}
                pts.append({"id": t["id"], "abbrev": t.get("abbrev") if t.get("id") in NFL or t.get("id") == 0 else "", "proGamesByScoringPeriod": keep})
            return {"settings": {"proTeams": pts}}
        raise Refused("unknown kind")

    @property
    def week(self):
        for k in ("status", "boxscore", "roster"):
            w = d(self.raw.get(k)).get("scoringPeriodId")
            if type(w) is int:
                return w
        return None

    def problems(self, text):
        """Kinds of leftover private data in [text] (never the data itself)."""
        found = set()
        low = text.lower()
        if GUID.search(text):
            found.add("a GUID")
        if "espn_s2" in low or "swid" in low:
            found.add("a cookie name")
        if BANNED_KEYS.search(text):
            found.add("a member, owner, name or logo field")
        for host in URL.findall(text):
            if not (host.lower() == "espncdn.com" or host.lower().endswith(".espncdn.com")):
                found.add("an outside URL")
        for kind, s in self.secrets:
            # 1.40: a short name (3 or 4 letters, a team abbreviation or a nickname) counts only as a whole word; inside
            # "sample" or "LOSERS_CONSOLATION_LADDER" it is a false alarm. Longer ones count anywhere.
            if (s in low) if len(s) >= 5 else re.search(r"(?<![a-z0-9])%s(?![a-z0-9])" % re.escape(s), low):
                found.add("a real %s" % kind)
        return sorted(found)


def read_cookies(path):
    """espn_s2 and SWID values and the league id from the cookie file, for comparison only. Never printed."""
    try:
        with open(os.path.expanduser(path)) as f:
            c = json.load(f)
    except (OSError, ValueError):
        raise Refused("can't read the cookie file; refusing (it's needed to check nothing survived)")
    vals = [c.get(k) for k in ("espn_s2", "swid", "SWID") if isinstance(c.get(k), str) and c.get(k)]
    if not vals:
        raise Refused("the cookie file has no espn_s2 or SWID; refusing")
    lid = c.get("league_id")
    return vals, (str(lid) if lid is not None and str(lid).isdigit() else None)


def scrub(raw_dir, out_dir, cookie_file, keep_raw=False, out=print):
    vals, league = read_cookies(cookie_file)
    if not league:
        raise Refused("the cookie file names no league_id; refusing (the real id must be checked for)")
    raw, paths = {}, {}
    for kind in OUT_NAMES:
        p = os.path.join(raw_dir, kind + ".json")
        if os.path.exists(p):
            with open(p, "rb") as f:
                try:
                    raw[kind] = json.loads(f.read().decode("utf-8"))
                except (ValueError, RecursionError):
                    raise Refused("%s.json isn't readable JSON; nothing written" % kind) from None
            paths[kind] = p
    if not raw:
        raise Refused("no raw answers in that folder")
    odd = sorted(OUT_NAMES[k] for k, obj in raw.items() if not isinstance(obj, dict))
    if odd:
        raise Refused("not ESPN's shape (not a JSON object): %s; nothing written" % ", ".join(odd))
    try:
        sc = Scrubber(raw, vals, league)
        built = {kind: json.dumps(sc.build(kind, obj), indent=1, sort_keys=True, allow_nan=False) + "\n" for kind, obj in raw.items()}
    except (TypeError, AttributeError, KeyError, IndexError, ValueError, RecursionError) as e:  # review N6: refuse, never crash
        raise Refused("a raw answer isn't shaped the way ESPN's are (%s); nothing written" % type(e).__name__) from None
    bad = {OUT_NAMES[k]: sc.problems(t) for k, t in built.items()}
    bad = {k: v for k, v in bad.items() if v}
    if bad:
        raise Refused("refusing to write; still present: " + "; ".join("%s: %s" % (k, ", ".join(v)) for k, v in sorted(bad.items())))
    os.makedirs(out_dir, exist_ok=True)
    for kind, text in built.items():
        with open(os.path.join(out_dir, OUT_NAMES[kind]), "w") as f:
            f.write(text)
        out("wrote %s (%d bytes)" % (OUT_NAMES[kind], len(text)))
    mine = None
    try:
        with open(os.path.expanduser(cookie_file)) as f:
            mine = sc.teams.get(json.load(f).get("team_id"))
    except (OSError, ValueError):
        pass
    out("teams %d, players %d; your team is fake id %s" % (len(sc.teams), len(sc.players), mine))
    if not keep_raw:
        for p in paths.values():
            os.remove(p)
        out("deleted %d raw answers" % len(paths))
    return built


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--raw", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--cookies", default="~/.config/espn-draft/config.json")
    ap.add_argument("--keep-raw", action="store_true")
    a = ap.parse_args(argv)
    try:
        scrub(a.raw, a.out, a.cookies, a.keep_raw)
    except Refused as e:
        print("scrub: %s" % e, file=sys.stderr)
        return 1
    except (OSError, ValueError) as e:
        print("scrub: can't read a raw answer (%s)" % type(e).__name__, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
