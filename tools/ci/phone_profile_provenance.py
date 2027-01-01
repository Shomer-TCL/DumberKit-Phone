"""Regenerate the reviewed Phone profile from the exact observed Android 11 evidence.

No source guessing or wildcard rules. Validate every captured app-owned
descriptor against class and method definitions in the exact non-minified
capture APK. This is an offline review utility, not runtime app behavior.
"""
import argparse
import hashlib
import re
import struct
from collections import Counter
from pathlib import Path
from zipfile import ZipFile

APK_SHA = "6cb44156c9d2dcf01ce3695ad89c39c57c07f90a4689370bfbc79cb1f645cdad"
RAW_SHAS = (
    "d40077494b3b9dcfc6c3c06f4372282ded787ed6c825f73303bc33d50b770004",
    "0fd3ecebf3c5675eec55a6bcc3bfeecb2dd02378bf2735721dcf18f9241ce149",
)
OWNER = r"Lcom/shomer/phone/[^;\s*?]+;"
RULE = re.compile(r"^(?P<flags>[HSP]{1,3})?(?P<owner>" + OWNER +
                  r")(?P<method>->[^()\s*?]+\([^)]*\)[^\s*?]+)?$")


def verified(path, sha):
    data = path.read_bytes()
    assert hashlib.sha256(data).hexdigest() == sha, f"Unexpected {path.name} identity"
    return data


def read_rules(raw):
    rules = {}
    for line in raw.decode("utf-8").splitlines():
        line = line.strip()
        match = RULE.fullmatch(line)
        if not match:
            if re.match(r"^[HSP]*Lcom/shomer/phone/", line):
                raise ValueError("Malformed app-owned ART rule")
            continue
        flags, owner, method = match["flags"] or "", match["owner"], match["method"]
        assert (method is None) == (not flags)
        assert len(set(flags)) == len(flags)
        assert "/testing/" not in owner and "/debug/" not in owner
        desc = owner + (method or "")
        rules[desc] = rules.get(desc, set()) | set(flags)
    return rules


def dex_definitions(data):
    """Read actual DEX declared class_data_item methods, not referenced method IDs."""
    assert data[:4] == b"dex\n" and len(data) >= 112
    def u32(off):
        return struct.unpack_from("<I", data, off)[0]

    def u16(off):
        return struct.unpack_from("<H", data, off)[0]

    def leb(off):
        result = 0
        for n in range(5):
            value = data[off + n]
            result |= (value & 127) << (7 * n)
            if value < 128:
                return result, off + n + 1
        raise ValueError("Invalid unsigned LEB128")

    assert u32(32) == len(data) and u32(40) == 0x12345678
    string_count, string_off, type_count, type_off, proto_count, proto_off = struct.unpack_from("<6I", data, 56)
    method_count, method_off, class_count, class_off = struct.unpack_from("<4I", data, 88)
    strings = []
    for i in range(string_count):
        _, pos = leb(u32(string_off + 4 * i))
        # MUTF-8 special encodings occur in arbitrary literal strings, not
        # the ASCII app descriptors being verified. Keep surrogate pairs.
        raw = data[pos:data.index(b"\0", pos)].replace(b"\xc0\x80", b"\0")
        strings.append(raw.decode("utf-8", errors="surrogatepass"))
    types = [strings[u32(type_off + 4 * i)] for i in range(type_count)]
    protos = []
    for i in range(proto_count):
        _, return_type, params = struct.unpack_from("<3I", data, proto_off + 12 * i)
        args = "" if not params else "".join(types[u16(params + 4 + 2 * j)] for j in range(u32(params)))
        protos.append("(" + args + ")" + types[return_type])
    methods = []
    for i in range(method_count):
        owner, proto, name = struct.unpack_from("<HHI", data, method_off + 8 * i)
        methods.append(types[owner] + "->" + strings[name] + protos[proto])
    defined = set()
    for i in range(class_count):
        off = class_off + 32 * i
        owner, class_data = types[u32(off)], u32(off + 24)
        defined.add(owner)
        if not class_data:
            continue
        sizes = []
        pos = class_data
        for _ in range(4):
            size, pos = leb(pos)
            sizes.append(size)
        for _ in range(sizes[0] + sizes[1]):
            _, pos = leb(pos)  # field_idx_diff
            _, pos = leb(pos)  # access_flags
        for count in sizes[2:]:
            index = 0
            for _ in range(count):
                diff, pos = leb(pos)
                index += diff
                _, pos = leb(pos)
                _, pos = leb(pos)
                method = methods[index]
                assert method.startswith(owner + "->")
                defined.add(method)
    return defined


def selection(first, second, definitions):
    observed = first.keys() | second.keys()
    missing = observed - definitions
    assert not missing, f"{len(missing)} captured descriptors not declared in exact APK: {sorted(missing)[:8]}"
    stable = {}
    for rule in sorted(first.keys() & second.keys()):
        flags = first[rule] & second[rule]
        if "->" not in rule or flags:
            stable[rule] = flags
    assert len(first) == 2263 and len(second) == 2252 and len(stable) == 2252
    assert sum("->" in rule for rule in stable) == 1869
    # D8 external synthetic Lambda suffixes are assigned by capture compiler,
    # not stable source descriptors for the differently optimized R8 APK.
    selected = {
        rule: flags for rule, flags in stable.items()
        if "$$ExternalSynthetic" not in rule.split("->")[0]
    }
    assert len(selected) == 1799 and sum("->" in rule for rule in selected) == 1558
    assert len(selected) <= 1850 and sum("->" in rule for rule in selected) <= 1600
    lines = ["".join(flag for flag in "HSP" if flag in flags) + rule
             for rule, flags in selected.items()]
    counts = Counter("".join(flag for flag in "HSP" if flag in flags) for flags in selected.values())
    assert counts == {"HSP": 1036, "HP": 16, "P": 506, "": 241}
    for path in ("activities/MainActivity", "activities/DialpadActivity", "fragments/RecentsFragment",
                 "helpers/PhoneContactsIndex", "helpers/RecentsCache", "dialogs/NumberHistoryDialog",
                 "fragments/ContactsFragment", "fragments/FavoritesFragment", "activities/VisualVoicemailActivity"):
        assert any(rule.startswith("Lcom/shomer/phone/" + path + ";->") for rule in selected), path
    print("Stable app-owned: 2252 (1869 methods + 383 classes); omitted 453 external synthetics.")
    print("Reviewed: 1799 exact descriptors (1558 methods, 241 classes); flags:", dict(counts))
    return "\n".join(lines) + "\n"


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--apk", required=True, type=Path)
    p.add_argument("--first", required=True, type=Path)
    p.add_argument("--second", required=True, type=Path)
    p.add_argument("--out", required=True, type=Path)
    p.add_argument("--verify", action="store_true", help="Compare to existing output, do not rewrite")
    args = p.parse_args()
    verified(args.apk, APK_SHA)
    definitions = set()
    with ZipFile(args.apk) as apk:
        dex = [name for name in apk.namelist() if re.fullmatch(r"classes(?:[2-9]\d*)?\.dex", name)]
        assert dex
        for name in dex:
            definitions.update(dex_definitions(apk.read(name)))
    print(f"Exact capture APK: {len(dex)} DEX, {len(definitions)} defined class/method descriptors")
    profile = selection(read_rules(verified(args.first, RAW_SHAS[0])),
                        read_rules(verified(args.second, RAW_SHAS[1])), definitions)
    if args.verify:
        assert args.out.read_bytes() == profile.encode("utf-8"), "Profile differs from reviewed observed subset"
    else:
        args.out.write_bytes(profile.encode("utf-8"))
    print("Profile SHA256", hashlib.sha256(profile.encode("utf-8")).hexdigest())


if __name__ == "__main__":
    main()
