"""Filter observed non-obfuscated ART rules to reproducible app-owned entries."""
import argparse
from pathlib import Path
import re
import unittest

OWNER = r"Lcom/shomer/phone/[^;\s*?]+;"
RULE = re.compile(r"^(?P<flags>[HSP]{1,3})?(?P<owner>" + OWNER +
                  r")(?P<method>->[^()\s*?]+\([^)]*\)[^\s*?]+)?$")


def read_rules(paths):
    result = {}
    for path in paths:
        for raw in Path(path).read_text(encoding="utf-8", errors="strict").splitlines():
            line = raw.strip()
            if not line or "Lcom/shomer/phone/" not in line:
                continue
            match = RULE.fullmatch(line)
            if not match:
                # A library method can reference app types as parameters; ignore
                # those, but malformed app-owned descriptors are not accepted.
                if re.match(r"^[HSP]*Lcom/shomer/phone/", line):
                    raise ValueError("Malformed app-owned ART descriptor")
                continue
            owner, method, flags = match["owner"], match["method"], match["flags"] or ""
            if "/testing/" in owner or "/debug/" in owner:
                raise ValueError("Debug-only source leaked into capture")
            if (method is None) != (flags == ""):
                raise ValueError("ART class/method flags are inconsistent")
            if len(set(flags)) != len(flags):
                raise ValueError("Duplicate ART method flag")
            rule = owner + (method or "")
            result[rule] = result.get(rule, set()) | set(flags)
    return result


def reproducible(first, second, max_methods=1500):
    """Require both independent runs to observe the same rule and method flags."""
    selected = []
    for rule in sorted(first.keys() & second.keys()):
        flags = first[rule] & second[rule]
        if "->" in rule and not flags:
            continue
        prefix = "".join(flag for flag in "HSP" if flag in flags)
        selected.append(prefix + rule)
    methods = [line for line in selected if "->" in line]
    if not methods or len(methods) > max_methods:
        raise ValueError(f"Observed stable method count {len(methods)} is outside review bounds")
    return selected


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--first", nargs="+", type=Path)
    parser.add_argument("--second", nargs="+", type=Path)
    parser.add_argument("--out", type=Path)
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        suite = unittest.defaultTestLoader.loadTestsFromTestCase(RulesTest)
        if not unittest.TextTestRunner(verbosity=2).run(suite).wasSuccessful():
            raise SystemExit(1)
        return
    if not (args.first and args.second and args.out):
        parser.error("Specify two independent captures and output")
    first, second = read_rules(args.first), read_rules(args.second)
    selected = reproducible(first, second)
    for owner in ("MainActivity", "DialpadActivity"):
        if not any(f"/activities/{owner};->" in rule for rule in selected):
            raise SystemExit(f"Stable capture missing observed {owner} methods/classes")
    if not any("/fragments/RecentsFragment" in rule and "->" in rule for rule in selected):
        raise SystemExit("Stable capture missing Recents rendering path")
    args.out.write_text("\n".join(selected) + "\n", encoding="utf-8")
    print(f"App-owned descriptors: first={len(first)}, second={len(second)}, stable={len(selected)}, "
          f"methods={sum('->' in entry for entry in selected)}")


class RulesTest(unittest.TestCase):
    def test_intersection_preserves_only_repeated_flags(self):
        base = "Lcom/shomer/phone/activities/MainActivity;->onCreate(Landroid/os/Bundle;)V"
        other = "Lcom/shomer/phone/activities/DialpadActivity;->onCreate(Landroid/os/Bundle;)V"
        self.assertEqual(["HS" + base], reproducible({base: {"H", "S", "P"}, other: {"S"}},
                                                    {base: {"H", "S"}}))

    def test_conflicting_flags_and_excess_fail(self):
        one = "Lcom/shomer/phone/A;->one()V"
        two = "Lcom/shomer/phone/A;->two()V"
        with self.assertRaises(ValueError):
            reproducible({one: {"H"}}, {one: {"S"}})
        with self.assertRaises(ValueError):
            reproducible({one: {"H"}, two: {"H"}}, {one: {"H"}, two: {"H"}}, max_methods=1)

    def test_filter_library_and_reject_wildcards_or_fixture(self):
        import tempfile
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "profile.txt"
            own = "Lcom/shomer/phone/App;->onCreate()V"
            path.write_text("H" + own + "\nSP" + own +
                            "\nHLandroidx/Foo;->bar(Lcom/shomer/phone/App;)V\n"
                            "Lcom/shomer/phone/App;\n")
            self.assertEqual({own: {"H", "S", "P"}, "Lcom/shomer/phone/App;": set()}, read_rules([path]))
            for invalid in ("HLcom/shomer/phone/**;->foo()V", "HLcom/shomer/phone/testing/Fake;->foo()V"):
                path.write_text(invalid)
                with self.assertRaises(ValueError):
                    read_rules([path])


if __name__ == "__main__":
    main()
