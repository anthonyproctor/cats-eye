"""tools/scrub_fantasy_fixture.py (1.33): python3 -m unittest test_scrub_fantasy_fixture.

Fake values only. Nothing here reads a real cookie file: every run names a temp one.
"""
import io
import json
import os
import shutil
import tempfile
import unittest

import scrub_fantasy_fixture as s

HERE = os.path.dirname(os.path.abspath(__file__))
FIXTURES = os.path.join(HERE, "..", "hub", "fixtures", "fantasy")
FAKE_S2 = "AEBscrubPlantedS2cookie%2Bnot%2Freal0123456789"
FAKE_SWID = "{12345678-9ABC-DEF0-1234-56789ABCDEF0}"
REAL_LEAGUE = 7777777
RAW_FOR = {"status": "status.json", "settings": "settings.json", "team": "team_standings.json", "boxscore": "boxscore_live.json",
           "roster": "roster.json", "proteam": "proteam_week.json"}


def load(name):
    with open(os.path.join(FIXTURES, name)) as f:
        return json.load(f)


def realistic_raw():
    """The committed fixtures turned back into something shaped like ESPN's raw answers: the real-looking league id,
    members with names and the SWID, owners, logos on other hosts, real-looking team and player names."""
    raw = {k: load(v) for k, v in RAW_FOR.items()}
    for k in ("status", "settings", "team", "boxscore", "roster"):
        raw[k]["id"] = REAL_LEAGUE
    raw["settings"]["settings"]["name"] = "Riverside Gridiron Club"
    raw["settings"]["settings"]["scheduleSettings"]["divisions"] = [{"id": 0, "name": "Northern Lights Division"}]
    for k in ("team", "boxscore"):
        raw[k]["members"] = [{"id": FAKE_SWID, "displayName": "gridirongreg", "firstName": "Gregory", "lastName": "Fairweather",
                              "notificationSettings": [{"id": FAKE_SWID}]}]
        for t in raw[k]["teams"]:
            t.update(name="Thunder Llamas %d" % t["id"], location="Thunder", nickname="Llamas %d" % t["id"], abbrev="TL%d" % t["id"],
                     owners=[FAKE_SWID], primaryOwner=FAKE_SWID, logo="https://i.pinimg.com/originals/llama%d.png" % t["id"])
    for k in ("boxscore", "roster"):
        sides = [m[x] for m in raw[k].get("schedule", []) for x in ("home", "away") if x in m]
        entries = [e for sd in sides for e in sd["rosterForCurrentScoringPeriod"]["entries"]]
        entries += [e for t in raw[k].get("teams", []) for e in (t.get("roster") or {}).get("entries", [])]
        for e in entries:
            pl = e["playerPoolEntry"]["player"]
            if e["playerId"] > 0:
                e["playerId"] = pl["id"] = e["playerPoolEntry"]["id"] = e["playerId"] - 9200000 + 4360000
                pl.update(fullName="Marcus Realname%d" % e["playerId"], firstName="Marcus", lastName="Realname%d" % e["playerId"])
            pl["ownership"] = {"percentOwned": 99.0}
            pl.setdefault("stats", []).append({"scoringPeriodId": 0, "appliedTotal": 210.0, "appliedStats": {"3": 1.0}})
    return raw


class ScrubTest(unittest.TestCase):
    def setUp(self):
        self.d = tempfile.mkdtemp()
        self.raw = os.path.join(self.d, "raw")
        self.out = os.path.join(self.d, "out")
        os.makedirs(self.raw)
        self.cookies = os.path.join(self.d, "cookies.json")
        with open(self.cookies, "w") as f:
            json.dump({"espn_s2": FAKE_S2, "swid": FAKE_SWID, "league_id": str(REAL_LEAGUE), "team_id": 12}, f)

    def tearDown(self):
        shutil.rmtree(self.d, ignore_errors=True)

    def write_raw(self, raw):
        for k, obj in raw.items():
            with open(os.path.join(self.raw, k + ".json"), "w") as f:
                json.dump(obj, f)

    def test_committed_fixtures_pass_the_check(self):
        sc = s.Scrubber({}, (), None)
        names = sorted(n for n in os.listdir(FIXTURES) if n.endswith(".json"))
        self.assertIn("boxscore_live.json", names)
        for n in names:
            with open(os.path.join(FIXTURES, n)) as f:
                self.assertEqual([], sc.problems(f.read()), n)

    def test_scrub_strips_and_maps_then_deletes_the_raw(self):
        self.write_raw(realistic_raw())
        lines = []
        built = s.scrub(self.raw, self.out, self.cookies, out=lines.append)
        self.assertEqual(sorted(RAW_FOR.values()), sorted(os.listdir(self.out)))
        self.assertEqual([], os.listdir(self.raw))  # raw answers deleted
        text = "".join(built.values()) + "\n".join(lines)
        for leak in (FAKE_S2, FAKE_SWID, FAKE_SWID.strip("{}").lower(), str(REAL_LEAGUE), "Gregory", "Fairweather", "gridirongreg", "Thunder",
                     "Llamas", "Realname", "Marcus", "pinimg", "Riverside", "Northern Lights", "ownership", "appliedStats", "4360"):
            self.assertNotIn(leak, text)
        box = json.loads(built["boxscore"])
        self.assertEqual(123456, box["id"])
        self.assertTrue(all(t["name"].startswith("Sample ") and t["abbrev"].startswith("SMP") for t in box["teams"]))
        ids = [e["playerId"] for m in box["schedule"] for x in ("home", "away") for e in m[x]["rosterForCurrentScoringPeriod"]["entries"]]
        self.assertTrue(all(9200000 < i < 9300000 or -16999 <= i <= -16000 for i in ids))
        roster = json.loads(built["roster"])
        self.assertTrue({e["playerId"] for t in roster["teams"] for e in t["roster"]["entries"]} & set(ids))  # one map for all files
        self.assertTrue(any("fake id" in l for l in lines))

    def test_keep_raw(self):
        self.write_raw(realistic_raw())
        s.scrub(self.raw, self.out, self.cookies, keep_raw=True, out=lambda *_: None)
        self.assertEqual(len(RAW_FOR), len(os.listdir(self.raw)))

    def test_refuses_when_anything_survives(self):
        raw = realistic_raw()
        raw["roster"]["teams"][0]["roster"]["entries"][0]["injuryStatus"] = "Thunder Llamas 3"  # a kept field carrying a real name
        self.write_raw(raw)
        with self.assertRaises(s.Refused) as e:
            s.scrub(self.raw, self.out, self.cookies, out=lambda *_: None)
        self.assertIn("a real name", str(e.exception))
        self.assertNotIn("Thunder", str(e.exception))
        self.assertFalse(os.path.exists(self.out))  # nothing written
        self.assertEqual(len(RAW_FOR), len(os.listdir(self.raw)))  # and nothing deleted
        sc = s.Scrubber(realistic_raw(), [FAKE_S2, FAKE_SWID], str(REAL_LEAGUE))
        cases = {'{"x": "%s"}' % FAKE_SWID: "a GUID", '{"x": "12345678-9abc-def0-1234-56789abcdef0"}': "a GUID",
                 '{"espn_s2": 1}': "a cookie name", '{"x": "SWID"}': "a cookie name",
                 '{"members": []}': "a member, owner, name or logo field", '{"firstName": "x"}': "a member, owner, name or logo field",
                 '{"logo": ""}': "a member, owner, name or logo field", '{"x": "https://i.pinimg.com/a.png"}': "an outside URL",
                 '{"x": "//evil.example/a"}': "an outside URL", '{"x": "%s"}' % REAL_LEAGUE: "a real league id",
                 '{"x": "%s"}' % FAKE_S2[:30].replace("%2B", "+"): None, '{"x": "%s"}' % FAKE_S2: "a real cookie",
                 '{"x": "AEBscrubPlantedS2cookie+not/real0123456789"}': "a real cookie", '{"x": "gregory"}': "a real name"}
        for text, want in cases.items():
            got = sc.problems(text)
            if want is None:
                self.assertEqual([], got, text)
            else:
                self.assertIn(want, got, text)
        self.assertEqual([], sc.problems('{"x": "https://a.espncdn.com/i/headshots/nfl/players/full/1.png", "y": "D/ST", "z": "DEN"}'))

    def test_refuses_without_the_cookie_file_or_league(self):
        self.write_raw(realistic_raw())
        with self.assertRaises(s.Refused):
            s.scrub(self.raw, self.out, os.path.join(self.d, "missing.json"), out=lambda *_: None)
        with open(self.cookies, "w") as f:
            json.dump({"espn_s2": FAKE_S2, "swid": FAKE_SWID}, f)
        with self.assertRaises(s.Refused):
            s.scrub(self.raw, self.out, self.cookies, out=lambda *_: None)
        self.assertFalse(os.path.exists(self.out))

    def test_odd_raw_answers_refuse_cleanly(self):
        """Review N6: a refusal, never a TypeError."""
        from unittest import mock
        for bad in ([1, 2], "x", None):
            raw = realistic_raw()
            raw["boxscore"] = bad
            shutil.rmtree(self.raw); os.makedirs(self.raw)
            self.write_raw(raw)
            with self.assertRaises(s.Refused):
                s.scrub(self.raw, self.out, self.cookies, out=lambda *_: None)
        with open(os.path.join(self.raw, "boxscore.json"), "w") as f:
            f.write("{not json")
        with self.assertRaises(s.Refused):
            s.scrub(self.raw, self.out, self.cookies, out=lambda *_: None)
        shutil.rmtree(self.raw); os.makedirs(self.raw)
        self.write_raw(realistic_raw())
        with mock.patch.object(s.Scrubber, "build", side_effect=TypeError("odd")):
            with self.assertRaises(s.Refused):
                s.scrub(self.raw, self.out, self.cookies, out=lambda *_: None)
        self.assertFalse(os.path.exists(self.out))

    def test_main_prints_no_values(self):
        raw = realistic_raw()
        raw["roster"]["teams"][0]["roster"]["entries"][0]["injuryStatus"] = FAKE_S2
        self.write_raw(raw)
        import contextlib
        err = io.StringIO()
        with contextlib.redirect_stderr(err), contextlib.redirect_stdout(err):
            self.assertEqual(1, s.main(["--raw", self.raw, "--out", self.out, "--cookies", self.cookies]))
        self.assertNotIn(FAKE_S2, err.getvalue())
        self.assertIn("a real cookie", err.getvalue())


if __name__ == "__main__":
    unittest.main()
