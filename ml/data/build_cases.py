"""
Builds ml/data/cases/*.json and ml/data/none.json from the plain-text sources in ml/data/src/.

    python ml/data/build_cases.py

Source line format: "text | a- b+" (fact codes below, + yes, - no, only what the sentence itself says).
Case ids are the guidance topic ids in core/src/main/resources/data/cards.json, so the model's answer opens
that topic's steps and animations. Steps are not copied here: they live in cards.json.
"""
import json, os, re, sys

HERE = os.path.dirname(os.path.abspath(__file__))
CODES = {
    "sd": "scene_danger", "a": "awake", "b": "breathing_normally", "t": "can_talk_or_cough", "hb": "heavy_bleeding",
    "tb": "trouble_breathing", "sw": "swelling_or_hives", "cp": "chest_pain", "st": "stroke_signs", "sz": "seizing",
    "w": "in_water", "hi": "head_injury", "sp": "spine_risk", "li": "limb_injury", "bu": "burned", "ts": "took_something",
    "bs": "bitten_or_stung", "d": "diabetic", "hot": "too_hot", "cold": "too_cold", "pg": "pregnant", "baby": "baby",
}
# What is true of each case as a whole: the answers the question engine expects. Used to build dialogue states.
PROFILES = {
    "not_breathing": {"awake": "no", "breathing_normally": "no"},
    "unresponsive": {"awake": "no", "breathing_normally": "yes"},
    "choking": {"awake": "yes", "can_talk_or_cough": "no"},
    "heavy_bleeding": {"heavy_bleeding": "yes"},
    "seizure": {"seizing": "yes"},
    "chest_pain": {"chest_pain": "yes", "awake": "yes"},
    "stroke": {"stroke_signs": "yes"},
    "allergic_reaction": {"swelling_or_hives": "yes"},
    "asthma": {"trouble_breathing": "yes", "awake": "yes", "can_talk_or_cough": "yes", "swelling_or_hives": "no"},
    "diabetic": {"diabetic": "yes"},
    "heat_illness": {"too_hot": "yes"},
    "poisoning": {"took_something": "yes"},
    "drowning": {"in_water": "yes"},
    "eye_injury": {},
    "nosebleed": {"heavy_bleeding": "no"},
    "bites_stings": {"bitten_or_stung": "yes", "swelling_or_hives": "no"},
    "burn": {"burned": "yes"},
    "head_neck": {"head_injury": "yes"},
    "fracture": {"limb_injury": "yes", "heavy_bleeding": "no"},
    "vomiting": {},
    "dizzy": {"awake": "yes"},
    "cold": {"too_cold": "yes"},
}


def parse(path):
    cases, case = {}, None
    for n, raw in enumerate(open(path, encoding="utf-8"), 1):
        line = raw.rstrip("\n")
        if not line.strip() or line.startswith("# "):
            continue
        if line.startswith("## "):
            case = line[3:].strip()
            cases.setdefault(case, [])
            continue
        text, _, codes = line.partition("|")
        facts = {}
        for c in codes.split():
            m = re.fullmatch(r"([a-z]+)([+-])", c)
            if not m or m.group(1) not in CODES:
                sys.exit(f"{path}:{n}: bad fact code {c!r}")
            facts[CODES[m.group(1)]] = "yes" if m.group(2) == "+" else "no"
        if case is None:
            cases.setdefault("none", []).append({"text": text.strip(), "facts": {}})
        else:
            cases[case].append({"text": text.strip(), "facts": facts})
    return cases


def main():
    cards = json.load(open(os.path.join(HERE, "..", "..", "core", "src", "main", "resources", "data", "cards.json"), encoding="utf-8"))
    topics = {t["id"]: t for t in cards["guidance"]}
    merged = {}
    for f in ["urgent.txt", "other.txt", "lookalikes.txt"]:
        for case, ex in parse(os.path.join(HERE, "src", f)).items():
            merged.setdefault(case, []).extend(ex)
    none = parse(os.path.join(HERE, "src", "none.txt")).get("none", [])

    out = os.path.join(HERE, "cases")
    for old in os.listdir(out):
        os.remove(os.path.join(out, old))
    total = 0
    for case, ex in merged.items():
        if case not in topics:
            print(f"SKIPPED {case!r}: no guide with this id in cards.json yet (sentences kept for when it exists)")
            continue
        seen, uniq = set(), []
        for e in ex:
            k = e["text"].lower()
            if k not in seen:
                seen.add(k); uniq.append(e)
        json.dump({"id": case, "title": topics[case]["title"], "urgent": bool(topics[case].get("urgent")),
                   "facts": PROFILES[case], "examples": uniq},
                  open(os.path.join(out, case + ".json"), "w", encoding="utf-8"), indent=1, ensure_ascii=False)
        total += len(uniq)
        print(f"{case:<18} {len(uniq)}")
    json.dump({"_comment": "Built from src/none.txt by build_cases.py.", "examples": none},
              open(os.path.join(HERE, "none.json"), "w", encoding="utf-8"), indent=1, ensure_ascii=False)
    vague = []
    for n, raw in enumerate(open(os.path.join(HERE, "src", "vague.txt"), encoding="utf-8"), 1):
        if not raw.strip() or raw.startswith("#"):
            continue
        text, _, ids = raw.partition("|")
        ids = [i for i in ids.split() if i in merged and i in topics]
        if len(ids) >= 2:
            vague.append({"text": text.strip(), "cases": ids})
    json.dump({"_comment": "Built from src/vague.txt by build_cases.py. Sentences that fit several cases.", "examples": vague},
              open(os.path.join(HERE, "vague.json"), "w", encoding="utf-8"), indent=1, ensure_ascii=False)
    print(f"cases={total and len([c for c in merged if c in topics])} sentences={total} none={len(none)} vague={len(vague)}")


if __name__ == "__main__":
    main()
