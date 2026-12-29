"""Native public-detail route regression for an ephemeral Android 11 emulator
with the exact Phone and Contacts test APKs installed, reusing ShomerDump.

Run from either debug or release-test joint lane with SHOMER_PACKAGE and
SHOMER_CONTACTS_PACKAGE set to the installed variants and ANDROID_SERIAL=emulator-5554.
No private data, real contact writes, calls, messages, or production files.
"""
import os
from contextlib import contextmanager
import re
import subprocess
import time
import xml.etree.ElementTree as ET

import android_smoke as phone

CONTACTS = os.environ["SHOMER_CONTACTS_PACKAGE"]
assert CONTACTS in ("com.shomer.contacts", "com.shomer.contacts.debug")
assert phone.PACKAGE in ("com.shomer.phone", "com.shomer.phone.debug")
BASE = "content://com.android.contacts/"
RAW = BASE + "raw_contacts"
DATA = BASE + "data"


def all_nodes(package):
    phone.shell("rm", "-f", phone.DUMP_PATH)
    assert "dumped to" in phone.dump_screen()
    return [node.attrib for node in ET.fromstring(phone.adb("exec-out", "cat", phone.DUMP_PATH)).iter("node")
            if node.get("package") == package]


def wait(what, condition, timeout=40):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        try:
            if condition():
                return
        except (ET.ParseError, subprocess.SubprocessError, AssertionError):
            pass
        time.sleep(0.2)
    raise AssertionError(what)


def raw_ids():
    return [int(re.search(r"_id=(\d+)", row).group(1)) for row in
            phone.rows(phone.content("query", "--uri", RAW, "--projection", "_id"))]


def aggregate(raw):
    stored = phone.rows(phone.content("query", "--uri", RAW, "--projection", "contact_id:deleted",
                                      "--where", phone.quoted(f"_id={raw}")))
    assert len(stored) == 1 and "deleted=0" in stored[0], stored
    return int(re.search(r"contact_id=(\d+)", stored[0]).group(1))


def seed(label, number, organization=False, groupable=False):
    old = set(raw_ids())
    phone.content("insert", "--uri", RAW, "--bind", "aggregation_mode:i:0")
    IDs = set(raw_ids()) - old
    assert len(IDs) == 1, IDs
    raw = IDs.pop()
    for mimetype, value in (("organization" if organization else "name", label), ("phone_v2", number)):
        kind = ("--bind", "data2:i:2") if mimetype == "phone_v2" else ()
        phone.content("insert", "--uri", DATA, "--bind", f"raw_contact_id:i:{raw}",
                      "--bind", "mimetype:s:vnd.android.cursor.item/" + mimetype,
                      "--bind", "data1:s:" + phone.quoted(value), *kind)
    if organization:
        labels = phone.rows(phone.content("query", "--uri", DATA, "--projection", "mimetype",
                                          "--where", phone.quoted(f"raw_contact_id={raw}")))
        assert any("organization" in row for row in labels) and not any("item/name" in row for row in labels), labels
    wait("raw contact is aggregated", lambda: aggregate(raw) > 0)
    return raw


def open_card(raw, number, expected_other=None):
    phone.start("-a", "android.intent.action.DIAL", "-d", "tel:" + number, "-p", phone.PACKAGE)
    phone.wait_until("dialpad with an exact suggestion", lambda ui:
                     phone.has_number(ui, number) and phone.resource(ui, "dialpad_list"))
    phone.key("DPAD_DOWN")
    # Do not press OK on the typed number (which would place a call).
    phone.wait_until("focus moved onto the contact result", lambda ui:
                     phone.resource(ui, "dialpad_list") and
                     not any(n.get("focused") == "true" for n in phone.number_field(ui)))
    phone.key("DPAD_CENTER")
    expect_card(raw, number, expected_other)


def expect_card(raw, number, expected_other=None):
    def exact_card():
        activity = phone.shell("dumpsys", "activity", "activities")
        resumed = [line for line in activity.splitlines() if "topResumedActivity" in line or "mResumedActivity" in line]
        if not any(CONTACTS + "/" in line and "ExternalViewContactActivity" in line for line in resumed):
            return False
        nodes = all_nodes(CONTACTS)
        values = [phone.digits(node.get("text", "")) for node in nodes]
        if not any(val.endswith(number) for val in values):
            return False
        assert expected_other is None or not any(val.endswith(expected_other) for val in values)
        # Android may redact Intent data in dumpsys. When an ID is printed, verify it too;
        # the exact displayed phone number (and absence of the linked sibling number) is the user-facing proof.
        raw_routes = re.findall(r"dat=content://com\.android\.contacts/raw_contacts/(\d+)\b", activity)
        return not raw_routes or str(raw) in raw_routes

    wait("exact raw contact detail in the installed Contacts variant", exact_card)
    phone.key("BACK")
    phone.wait_until("back to Phone dialpad", phone.number_field)


def open_case_variant(label, raw, number, other):
    phone.start("-a", "android.intent.action.DIAL", "-d", "tel:2273", "-p", phone.PACKAGE)
    phone.wait_until("both genuinely distinct case-only records in the same T9 result",
                     lambda ui: phone.has_number(ui, "2273") and
                     any(n.get("text") == "Case Fixture" for n in ui) and
                     any(n.get("text") == "case fixture" for n in ui))
    def focused_label():
        phone.shell("rm", "-f", phone.DUMP_PATH)
        if "dumped to" not in phone.dump_screen():
            return False
        root = ET.fromstring(phone.adb("exec-out", "cat", phone.DUMP_PATH))
        return any(n.get("package") == phone.PACKAGE and n.get("focused") == "true" and
                   any(child.get("text") == label for child in n.iter("node"))
                   for n in root.iter("node"))
    # Exact focused record guard: never press the typed-number OK.
    for _ in range(3):
        phone.key("DPAD_DOWN")
        try:
            if focused_label():
                phone.key("DPAD_CENTER")
                expect_card(raw, number, other)
                return
        except (ET.ParseError, subprocess.SubprocessError):
            continue
    raise AssertionError("Could not focus the exact synthetic case-variant row")


@contextmanager
def keep_same_name_rows_in_debug():
    """Isolated emulator only, set the existing legacy merge preference for this reproduction.
    Never touch a real handset or production app prefs, and restore exact bytes."""
    assert phone.PACKAGE == "com.shomer.phone.debug"
    phone.shell("am", "force-stop", phone.PACKAGE)
    path = "shared_prefs/Prefs.xml"
    before = subprocess.check_output(("adb", "exec-out", "run-as", phone.PACKAGE, "cat", path))
    xml = ET.fromstring(before)
    old = [node for node in xml if node.attrib.get("name") == "merge_duplicate_contacts"]
    for node in old:
        xml.remove(node)
    ET.SubElement(xml, "boolean", {"name": "merge_duplicate_contacts", "value": "false"})
    changed = ET.tostring(xml, encoding="utf-8", xml_declaration=True)

    def replace(data):
        subprocess.run(("adb", "shell", f"run-as {phone.PACKAGE} sh -c 'cat > {path}'"),
                       input=data, check=True, timeout=25)

    replace(changed)
    try:
        yield
    finally:
        phone.shell("am", "force-stop", phone.PACKAGE)
        replace(before)


def main():
    for package in (phone.PACKAGE, CONTACTS):
        assert phone.shell("pm", "path", package).startswith("package:")
        phone.shell("pm", "grant", package, "android.permission.READ_CONTACTS")
    # Public chooser deliberately preserves release-first semantics when coinstalled.
    installed_release = phone.shell("pm", "path", "com.shomer.contacts").startswith("package:")
    assert CONTACTS == ("com.shomer.contacts" if installed_release else "com.shomer.contacts.debug")

    # Two similarly labelled independent public records, one without any StructuredName row.
    # The exact number search distinguishes records while preserving the existing merge preference.
    individual = seed("Route Fixture Person", "9229910101")
    organization = seed("route fixture organization", "9229910102", organization=True)
    open_card(individual, "9229910101", "9229910102")
    open_card(organization, "9229910102", "9229910101")
    print("PASS: organization-only public result opens its own detail, not the other similarly named row")

    if phone.PACKAGE.endswith(".debug"):
        # The default merge preference can intentionally combine public case-variant
        # names; exercise legacy merge-off here to prove two real valid rows don't get
        # collapsed by the identity fence. Exact repeated raw identity is a separate test.
        case_a = seed("Case Fixture", "9229910105")
        case_b = seed("case fixture", "9229910106", organization=True)
        phone.content("update", "--uri", BASE + "aggregation_exceptions", "--bind", "type:i:2",
                      "--bind", f"raw_contact_id1:i:{case_a}", "--bind", f"raw_contact_id2:i:{case_b}")
        wait("case variants remain separate provider aggregates", lambda: aggregate(case_a) != aggregate(case_b))
        with keep_same_name_rows_in_debug():
            open_case_variant("Case Fixture", case_a, "9229910105", "9229910106")
            open_case_variant("case fixture", case_b, "9229910106", "9229910105")
        print("PASS: case-only public labels with merge off route to their own records")

    # Two raw rows in one Android aggregate. Exact raw URI must not open first linked sibling.
    first = seed("Route Linked First", "9229910103", groupable=True)
    second = seed("Route Linked Second", "9229910104", groupable=True)
    phone.content("update", "--uri", BASE + "aggregation_exceptions", "--bind", "type:i:1",
                  "--bind", f"raw_contact_id1:i:{first}", "--bind", f"raw_contact_id2:i:{second}")
    wait("provider linked the two public raws", lambda: aggregate(first) == aggregate(second))
    open_card(first, "9229910103", "9229910104")
    open_card(second, "9229910104", "9229910103")
    print("PASS: linked aggregate opens each selected raw with its own phone number")

    # Live deleted rows must not linger as callable suggestions; don't hit OK once
    # focus returns to the typed number. The exact raw proof unit test covers an
    # observer-delayed deletion/reassignment before the actual route is launched.
    phone.start("-a", "android.intent.action.DIAL", "-d", "tel:9229910102", "-p", phone.PACKAGE)
    phone.wait_until("organization result before deletion", lambda ui: phone.resource(ui, "dialpad_list"))
    phone.content("delete", "--uri", RAW, "--where", phone.quoted(f"_id={organization}"))
    phone.wait_until("deleted contact removed from live dialpad", lambda ui:
                     phone.has_number(ui, "9229910102") and not phone.resource(ui, "dialpad_list"))
    phone.shell("pm", "revoke", phone.PACKAGE, "android.permission.READ_CONTACTS")
    phone.start("-a", "android.intent.action.DIAL", "-d", "tel:9229910101", "-p", phone.PACKAGE)
    phone.wait_until("revoked permission prevents a public contact route", lambda ui:
                     phone.has_number(ui, "9229910101") and not phone.resource(ui, "dialpad_list"))
    phone.shell("pm", "grant", phone.PACKAGE, "android.permission.READ_CONTACTS")
    print("PASS: deleted and permission-revoked public results are not openable")


if __name__ == "__main__":
    main()
