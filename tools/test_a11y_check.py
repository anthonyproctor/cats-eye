import unittest
from a11y_check import check, emulator_only

OK = """<hierarchy><node package="me.proctor.shieldplayer" focusable="true" focused="true" bounds="[0,0][10,10]" content-desc="" text="">
<node package="me.proctor.shieldplayer" focusable="false" bounds="[0,0][10,10]" content-desc="Profile: Pat" text=""/></node>
<node package="me.proctor.shieldplayer" focusable="true" bounds="[20,0][30,10]" content-desc="Settings" text=""/></hierarchy>"""
BAD = """<hierarchy><node package="me.proctor.shieldplayer" focusable="true" bounds="[0,0][10,10]" content-desc="" text=""/></hierarchy>"""


class A11yCheckTest(unittest.TestCase):
    def test_labels_found_on_node_or_same_bounds_child(self):
        problems, focused = check(OK)
        self.assertEqual([], problems)
        self.assertEqual("Profile: Pat", focused)

    def test_unlabeled_focusable_fails(self):
        self.assertEqual(["[0,0][10,10]"], check(BAD)[0])

    def test_a_smaller_labeled_child_is_not_enough(self):
        small = """<hierarchy><node package="me.proctor.shieldplayer" focusable="true" bounds="[80,830][613,926]" content-desc="" text="">
<node package="me.proctor.shieldplayer" focusable="false" bounds="[106,853][587,902]" content-desc="" text="Hi"/></node></hierarchy>"""
        self.assertEqual(["[80,830][613,926]"], check(small)[0])

    def test_a_border_inset_of_a_few_pixels_still_counts(self):
        inset = BAD.replace('text=""/>', 'text=""><node package="me.proctor.shieldplayer" focusable="false" bounds="[0,3][10,7]" content-desc="Keyboard" text=""/></node>')
        self.assertEqual([], check(inset)[0])

    def test_refuses_non_emulators(self):
        for s in (None, "", "192.168.1.30:5555", "SHIELD123"):
            with self.assertRaises(SystemExit):
                emulator_only(s)


if __name__ == "__main__":
    unittest.main()
