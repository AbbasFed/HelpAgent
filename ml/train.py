"""
Train the HelpAgent decision model (Jev-style): situation text -> case probabilities + yes/no/not_said per fact.

Usage (Colab or local):
    python ml/train.py --encoder BAAI/bge-small-en-v1.5 --epochs 5 --out ml/out/bge-small
    python ml/train.py --encoder BAAI/bge-small-en-v1.5 --epochs 1 --smoke   # quick check of the pipeline

Reads ml/data/facts.json, ml/data/cases/*.json, ml/data/none.json and, if present, ml/data/test.jsonl
(human-written test sentences, never trained on: {"text": ..., "case": ...} per line).
Writes model.onnx (+ model.int8.onnx), vocab.txt, meta.json (labels, temperatures, threshold) and metrics.json.
"""
import argparse, glob, json, math, os, random, re

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F
from transformers import AutoModel, AutoTokenizer

DATA = os.path.join(os.path.dirname(os.path.abspath(__file__)), "data")
FACT_VALUES = ["yes", "no", "not_said"]
NONE = "none"
VAGUE = "__vague__"   # rows that fit several cases; they carry "cands"


# ---------------- data ----------------

def load_data(data_dir=DATA):
    facts = json.load(open(os.path.join(data_dir, "facts.json"), encoding="utf-8"))["facts"]
    cases = [json.load(open(p, encoding="utf-8")) for p in sorted(glob.glob(os.path.join(data_dir, "cases", "*.json")))]
    none = json.load(open(os.path.join(data_dir, "none.json"), encoding="utf-8"))["examples"]
    labels = [c["id"] for c in cases] + [NONE]
    rows = []  # one per source sentence: text, case label, stated facts, case profile
    for c in cases:
        for e in c["examples"]:
            rows.append({"text": e["text"], "case": c["id"], "facts": e.get("facts", {}), "profile": c.get("facts", {})})
    for e in none:
        rows.append({"text": e["text"], "case": NONE, "facts": e.get("facts", {}), "profile": {}})
    vp = os.path.join(data_dir, "vague.json")
    if os.path.exists(vp):
        for e in json.load(open(vp, encoding="utf-8"))["examples"]:
            cands = [c for c in e["cases"] if c in labels]
            if len(cands) >= 2:
                rows.append({"text": e["text"], "case": VAGUE, "cands": cands, "facts": {}, "profile": {}})
    test = []
    tp = os.path.join(data_dir, "test.jsonl")
    if os.path.exists(tp):
        test = [json.loads(l) for l in open(tp, encoding="utf-8") if l.strip()]
    return facts, cases, labels, rows, test


def split(rows, val_frac, seed):
    """Split by source sentence, per case, so augmented copies never cross train/val."""
    rnd = random.Random(seed)
    by = {}
    for r in rows:
        by.setdefault(r["case"], []).append(r)
    tr, va = [], []
    for case, rs in by.items():
        rs = rs[:]
        rnd.shuffle(rs)
        k = max(1, round(len(rs) * val_frac)) if len(rs) >= 4 else 0
        va += rs[:k]
        tr += rs[k:]
    return tr, va


def load_multi(labels, data_dir=DATA):
    """Hand-written messages with several (or no) emergencies: src/multi.txt, "text | case case"."""
    out = []
    path = os.path.join(data_dir, "src", "multi.txt")
    if not os.path.exists(path):
        return out
    for raw in open(path, encoding="utf-8"):
        if not raw.strip() or raw.startswith("#"):
            continue
        text, _, ids = raw.partition("|")
        cases = [c for c in ids.split() if c in labels and c != NONE]
        out.append({"text": text.strip(), "cases": cases})
    return out


CONNECTORS = [" and ", ", and ", ". ", ", ", " and then ", ", then ", ". also ", " plus ", " and now ", ". now "]


def combine(rows, rnd, n):
    """n combined messages from single-case rows: 2-3 different emergencies, or one emergency wrapped in everyday
    filler ("we were at a party ... and he is not breathing"). Label = the set of cases in it."""
    by = {}
    for r in rows:
        if r["case"] not in (VAGUE,):
            by.setdefault(r["case"], []).append(r)
    cases = [c for c in by if c != NONE]
    out = []
    for _ in range(n):
        if rnd.random() < 0.7 and len(cases) >= 2:
            picked = rnd.sample(cases, rnd.choice([2, 2, 3]))
            parts = [rnd.choice(by[c])["text"] for c in picked]
        else:
            picked = [rnd.choice(cases)]
            filler = [rnd.choice(by[NONE])["text"] for _ in range(rnd.choice([1, 2]))] if NONE in by else []
            parts = filler + [rnd.choice(by[picked[0]])["text"]] if rnd.random() < 0.8 else [rnd.choice(by[picked[0]])["text"]] + filler
        text = parts[0]
        for p_ in parts[1:]:
            text += rnd.choice(CONNECTORS) + (p_[0].lower() + p_[1:] if p_ else p_)
        out.append({"text": text, "cases": picked})
    return out


# Emergencies that really happen together to ONE person (a crash, a fall, a fire, a near-drowning, an overdose...).
# Natural combined messages are built from these, with one person's pronouns throughout.
TOGETHER = [
    ["head_neck", "heavy_bleeding", "fracture"], ["head_neck", "heavy_bleeding", "not_breathing"], ["head_neck", "fracture", "unresponsive"],
    ["heavy_bleeding", "fracture"], ["heavy_bleeding", "dizzy"], ["heavy_bleeding", "unresponsive"], ["heavy_bleeding", "not_breathing"],
    ["head_neck", "fracture"], ["head_neck", "vomiting"], ["head_neck", "seizure"], ["head_neck", "unresponsive"], ["head_neck", "nosebleed"],
    ["burn", "asthma"], ["burn", "unresponsive"], ["burn", "eye_injury"], ["burn", "not_breathing"],
    ["drowning", "not_breathing"], ["drowning", "cold"], ["drowning", "unresponsive"], ["drowning", "head_neck"],
    ["allergic_reaction", "asthma"], ["allergic_reaction", "dizzy"], ["allergic_reaction", "vomiting"], ["bites_stings", "allergic_reaction"],
    ["bites_stings", "vomiting"], ["bites_stings", "dizzy"],
    ["poisoning", "vomiting"], ["poisoning", "seizure"], ["poisoning", "unresponsive"], ["poisoning", "not_breathing"], ["poisoning", "dizzy"],
    ["seizure", "head_neck"], ["seizure", "unresponsive"], ["seizure", "diabetic"], ["seizure", "heat_illness"],
    ["diabetic", "unresponsive"], ["diabetic", "dizzy"], ["diabetic", "stroke"],
    ["heat_illness", "dizzy"], ["heat_illness", "vomiting"], ["heat_illness", "unresponsive"], ["heat_illness", "seizure"],
    ["chest_pain", "dizzy"], ["chest_pain", "not_breathing"], ["chest_pain", "vomiting"], ["chest_pain", "unresponsive"],
    ["stroke", "head_neck"], ["stroke", "vomiting"], ["stroke", "unresponsive"],
    ["choking", "not_breathing"], ["choking", "unresponsive"], ["asthma", "not_breathing"], ["asthma", "dizzy"],
    ["cold", "unresponsive"], ["cold", "fracture"], ["fracture", "dizzy"], ["eye_injury", "head_neck"], ["vomiting", "dizzy"],
]
PRONOUNS = {"he": {"he": "he", "she": "he", "his": "his", "her": "his", "him": "him", "hers": "his", "himself": "himself", "herself": "himself",
                   "he's": "he's", "she's": "he's", "hes": "hes", "shes": "hes"},
            "she": {"he": "she", "she": "she", "his": "her", "her": "her", "him": "her", "hers": "hers", "himself": "herself", "herself": "herself",
                    "he's": "she's", "she's": "she's", "hes": "shes", "shes": "shes"}}
NATURAL_JOIN = [" and now ", ", and then ", ". now ", " and ", ", and also ", ". and ", ", plus ", " and after that "]


def same_person(text, who):
    """Rewrites he/she/his/her so a combined message is about one person."""
    m = PRONOUNS[who]
    return re.sub(r"\b(he's|she's|hes|shes|himself|herself|hers|his|her|him|he|she)\b", lambda x: m[x.group(1).lower()], text, flags=re.IGNORECASE)


def combine_natural(rows, rnd, n):
    """n messages about ONE person with emergencies that happen together ("he fell off the ladder, his leg is bent
    and now he isn't breathing"), sometimes after a line of backstory."""
    by = {}
    for r in rows:
        by.setdefault(r["case"], []).append(r)
    groups = [g for g in TOGETHER if all(c in by for c in g)]
    out = []
    for _ in range(n):
        g = rnd.choice(groups)
        picked = g if len(g) == 2 or rnd.random() < 0.6 else rnd.sample(g, 2)
        who = rnd.choice(["he", "she"])
        parts = [same_person(rnd.choice(by[c])["text"], who) for c in picked]
        text = parts[0]
        for p_ in parts[1:]:
            text += rnd.choice(NATURAL_JOIN) + p_[0].lower() + p_[1:]
        if NONE in by and rnd.random() < 0.25:
            text = rnd.choice(by[NONE])["text"] + rnd.choice([", ", ". ", " and "]) + text[0].lower() + text[1:]
        out.append({"text": text, "cases": list(picked)})
    return out


def multi_sets(rows, multi_rows, labels, seed, val_frac=0.2):
    """Train / validation messages for the multi-label output. Combined validation messages use only held-out
    sentences; every third hand-written message is held out. Deterministic, so compare.py rebuilds the same sets."""
    tr_rows, va_rows = split(rows, val_frac, seed)
    rnd = random.Random(seed + 1)
    tr = combine(tr_rows, rnd, 1500) + combine_natural(tr_rows, rnd, 3000) + [m for i, m in enumerate(multi_rows) if i % 3 != 0]
    va = combine(va_rows, random.Random(seed + 2), 150)
    hand = [m for i, m in enumerate(multi_rows) if i % 3 == 0]
    natural = combine_natural(va_rows, random.Random(seed + 3), 150)
    return tr, va, hand, natural


# ---------------- augmentation ----------------

KEYBOARD_NEIGHBOURS = "qwertyuiopasdfghjklzxcvbnm"


def noisy(text, rnd):
    """How people type and how speech recognition writes: lower case, no apostrophes or punctuation, small typos."""
    t = text
    if rnd.random() < 0.5:
        t = t.lower()
    if rnd.random() < 0.4:
        t = t.replace("'", "").replace("’", "")
    if rnd.random() < 0.3:
        t = re.sub(r"[.,!?;:]", "", t)
    if rnd.random() < 0.3:
        words = t.split()
        if words:
            i = rnd.randrange(len(words))
            w = words[i]
            if len(w) > 3:
                j = rnd.randrange(1, len(w) - 1)
                op = rnd.random()
                if op < 0.33:
                    w = w[:j] + w[j + 1:]                       # drop a letter
                elif op < 0.66:
                    w = w[:j] + w[j + 1] + w[j] + w[j + 2:]     # swap two letters
                else:
                    w = w[:j] + rnd.choice(KEYBOARD_NEIGHBOURS) + w[j + 1:]
                words[i] = w
            t = " ".join(words)
    if rnd.random() < 0.15:
        t = rnd.choice(["please help ", "oh my god ", "help ", "quick ", "um "]) + t
    return t


REPLIES = {"yes": ["yes", "yeah", "yep", "yes he is", "yes she is", "i think so"],
           "no": ["no", "nope", "not at all", "no he isnt", "i dont think so"],
           "not_said": ["not sure", "i dont know", "i cant tell"]}


def true_answer(fact, case, row, profiles):
    """What a person in this case would answer: the case profile, else what the sentence said, else no."""
    return profiles.get(case, {}).get(fact) or row["facts"].get(fact) or "no"


def consistent(cands, answers, profiles):
    """Cases that do not contradict any yes/no answer given so far."""
    return [c for c in cands if all(profiles.get(c, {}).get(f) in (None, v) for f, v in answers.items() if v != "not_said")]


def dialogue(row, case, cands, facts_by_id, profiles, rnd, max_q=3):
    """A dialogue state as the app builds it: the description plus 0-3 answered questions.
    Questions come from the true case's profile AND from look-alike cases' profiles (what the app asks to
    tell them apart), so the model learns what a yes and a no rule in and out. Answers can be "not sure".
    Returns (text, fact labels, case target distribution over cands, or None for a one-hot on case)."""
    labels = dict(row["facts"])
    text, answers = row["text"], {}
    own = [f for f in profiles.get(case, {}) if f not in labels]
    other = sorted({f for c in cands for f in profiles.get(c, {})} - set(own) - set(labels))
    rnd.shuffle(own); rnd.shuffle(other)
    for _ in range(rnd.randint(0, max_q)):
        pool = own if own and (not other or rnd.random() < 0.6) else other
        if not pool:
            break
        f = pool.pop()
        if f not in facts_by_id:
            continue
        v = true_answer(f, case, row, profiles)
        if rnd.random() < 0.1:
            v = "not_said"                      # the caller does not know
        text += f" | asked: {facts_by_id[f]['question']} answer: {rnd.choice(REPLIES[v]) if rnd.random() < 0.5 else REPLIES[v][0]}"
        answers[f] = v
        if v != "not_said":
            labels[f] = v
    target = None
    if row["case"] == VAGUE:
        left = consistent(cands, answers, profiles) or [case]
        target = {c: 1 / len(left) for c in left}
    return text, labels, target


def encode_examples(rows, labels, facts, rnd, copies, train, profiles=None):
    """Each example: (text, case target distribution, fact labels). Vague rows are training-only."""
    fid = [f["id"] for f in facts]
    fby = {f["id"]: f for f in facts}
    real = [l for l in labels if l != NONE]
    out = []
    for r in rows:
        if r["case"] == VAGUE and not train:
            continue   # vague rows are scored by vague_rows_logits / simulate
        for k in range(copies if train else 1):
            if train:
                if r["case"] == VAGUE:
                    case, cands = rnd.choice(r["cands"]), r["cands"]
                else:
                    case = r["case"]
                    cands = [case] + rnd.sample(real, 3)
                text, fl, target = dialogue(r, case, cands, fby, profiles, rnd)
                if k > 0:
                    text = noisy(text, rnd)
            else:
                text, fl, target = r["text"], r["facts"], None
                case = r["case"]
            dist = [0.0] * len(labels)
            for c, p in (target or {case: 1.0}).items():
                dist[labels.index(c)] = p
            real = labels[:-1]
            multi = None if r["case"] == VAGUE else [float(c == r["case"]) for c in real]
            out.append((text, dist, [FACT_VALUES.index(fl.get(f, "not_said")) for f in fid], multi))
    return out


def encode_multi(msgs, labels, rnd, copies, train):
    """Combined messages train only the multi-label output (no single case, no fact labels)."""
    real = labels[:-1]
    out = []
    for m in msgs:
        for k in range(copies if train else 1):
            text = noisy(m["text"], rnd) if train and k > 0 else m["text"]
            out.append((text, None, None, [float(c in m["cases"]) for c in real]))
    return out


# ---------------- the app's question loop, for testing ----------------

def pick_question(p, fp, labels, profiles, fid, order, asked):
    """The question the app would ask: the fact that best splits the likely cases (top cases up to 90% mass),
    skipping facts the model already reads from what was said. Ties go to Check-Call-Care order."""
    cands, mass = [], 0.0
    top = p.topk(4)
    for pr, i in zip(top.values.tolist(), top.indices.tolist()):
        cands.append((labels[i], pr)); mass += pr
        if mass >= 0.9:
            break
    best = None
    for k, f in enumerate(fid):
        if f in asked or (fp[k].max() > 0.85 and fp[k].argmax() != 2):
            continue
        g = {"yes": 0.0, "no": 0.0, None: 0.0}
        for c, pr in cands:
            g[profiles.get(c, {}).get(f)] += pr
        gain = sum(g.values()) - max(g.values())
        if gain < 0.02:
            continue
        key = (-round(gain, 1), order[f])
        if best is None or key < best[0]:
            best = (key, f)
    return best[1] if best else None


@torch.no_grad()
def simulate(model, tok, device, episodes, profiles, facts, labels, urgent, t_case, t_fact, threshold, max_len, max_q=3):
    """Plays the app on (row, true case) episodes: ask the most useful question until confident or max_q asked.
    The simulated caller answers from the true case. Scores what the user would actually get."""
    fby = {f["id"]: f for f in facts}
    order = {f["id"]: f["order"] for f in facts}
    fid = [f["id"] for f in facts]
    st = [{"text": r["text"], "asked": [], "case": c, "row": r, "done": False} for r, c in episodes]
    for step in range(max_q + 1):
        live = [x for x in st if not x["done"]]
        if not live:
            break
        cl, fl = logits_for(model, [(x["text"], [0.0] * len(labels), [2] * len(fid)) for x in live], tok, device, max_len)
        cp, fpr = F.softmax(cl / t_case, 1), F.softmax(fl / t_fact, -1)
        for x, p, fp in zip(live, cp, fpr):
            x["p"] = p
            q = None if (p.max() >= threshold or step == max_q) else pick_question(p, fp, labels, profiles, fid, order, x["asked"])
            if q is None:
                x["done"] = True
                continue
            v = true_answer(q, x["case"], x["row"], profiles)
            x["text"] += f" | asked: {fby[q]['question']} answer: {v}"
            x["asked"].append(q)
    n = len(st)
    out = {"n": n, "confident_right": 0, "confident_wrong": 0, "unsure_but_in_top2": 0, "lost": 0,
           "urgent_confident_wrong": 0, "avg_questions": 0.0, "per_case_confident_right": {}, "failures": []}
    per = {}
    for x in st:
        p = x["p"]; top2 = [labels[i] for i in p.topk(2).indices.tolist()]
        sure, right = p.max().item() >= threshold, top2[0] == x["case"]
        kind = ("confident_right" if right else "confident_wrong") if sure else ("unsure_but_in_top2" if x["case"] in top2 else "lost")
        out[kind] += 1
        if kind == "confident_wrong" and x["case"] in urgent:
            out["urgent_confident_wrong"] += 1
        out["avg_questions"] += len(x["asked"]) / n
        per.setdefault(x["case"], []).append(kind == "confident_right")
        if kind in ("confident_wrong", "lost"):
            out["failures"].append({"expected": x["case"], "got": top2, "p": round(p.max().item(), 3), "dialogue": x["text"]})
    for k in ["confident_right", "confident_wrong", "unsure_but_in_top2", "lost"]:
        out[k] = round(out[k] / n, 3)
    out["avg_questions"] = round(out["avg_questions"], 2)
    out["per_case_confident_right"] = {c: round(sum(v) / len(v), 2) for c, v in sorted(per.items())}
    return out


# ---------------- model ----------------

class DecisionModel(nn.Module):
    def __init__(self, encoder_name, n_cases, n_facts):
        super().__init__()
        self.encoder = AutoModel.from_pretrained(encoder_name)
        h = self.encoder.config.hidden_size
        self.dropout = nn.Dropout(0.1)
        self.case_head = nn.Linear(h, n_cases)
        self.fact_head = nn.Linear(h, n_facts * 3)
        # Multi-label: one independent yes/no per real case (sigmoid), so a message can hold several emergencies.
        self.multi_head = nn.Linear(h, n_cases - 1)
        self.n_facts = n_facts

    def forward(self, input_ids, attention_mask):
        hs = self.encoder(input_ids=input_ids, attention_mask=attention_mask).last_hidden_state
        m = attention_mask.unsqueeze(-1).to(hs.dtype)
        pooled = (hs * m).sum(1) / m.sum(1).clamp(min=1e-6)       # mean pooling
        pooled = self.dropout(pooled)
        return self.case_head(pooled), self.fact_head(pooled).view(-1, self.n_facts, 3), self.multi_head(pooled)


def batches(data, tok, bs, shuffle, rnd, max_len):
    """Yields enc, case target, fact target, multi target, and masks (case/fact, multi) for examples that lack one."""
    idx = list(range(len(data)))
    if shuffle:
        rnd.shuffle(idx)
    for i in range(0, len(idx), bs):
        b = [data[j] for j in idx[i:i + bs]]
        enc = tok([x[0] for x in b], padding=True, truncation=True, max_length=max_len, return_tensors="pt")
        nc = next((len(x[1]) for x in b if x[1] is not None), 1)
        nf = next((len(x[2]) for x in b if x[2] is not None), 1)
        nm = next((len(x[3]) for x in b if len(x) > 3 and x[3] is not None), 1)
        cy = torch.tensor([x[1] if x[1] is not None else [0.0] * nc for x in b], dtype=torch.float)
        fy = torch.tensor([x[2] if x[2] is not None else [2] * nf for x in b])
        my = torch.tensor([x[3] if len(x) > 3 and x[3] is not None else [0.0] * nm for x in b], dtype=torch.float)
        cmask = torch.tensor([float(x[1] is not None) for x in b])
        mmask = torch.tensor([float(len(x) > 3 and x[3] is not None) for x in b])
        yield enc, cy, fy, my, cmask, mmask


@torch.no_grad()
def logits_for(model, data, tok, device, max_len, bs=64):
    model.eval()
    cl, fl, ml = [], [], []
    for enc, *_ in batches(data, tok, bs, False, None, max_len):
        c, f, m = model(enc["input_ids"].to(device), enc["attention_mask"].to(device))
        cl.append(c.float().cpu()); fl.append(f.float().cpu()); ml.append(m.float().cpu())
    if not cl:
        return torch.zeros(0), torch.zeros(0)
    logits_for.multi = torch.cat(ml)   # the multi-label logits of the last call
    return torch.cat(cl), torch.cat(fl)


# ---------------- calibration + metrics ----------------

def fit_temperature(logits, targets):
    """One temperature that minimises validation log-loss (temperature scaling)."""
    log_t = torch.zeros(1, requires_grad=True)
    opt = torch.optim.LBFGS([log_t], lr=0.1, max_iter=200)

    def closure():
        opt.zero_grad()
        loss = F.cross_entropy(logits / log_t.exp(), targets)
        loss.backward()
        return loss
    opt.step(closure)
    return float(log_t.detach().exp().clamp(0.05, 20))


def ece(probs, targets, bins=10):
    conf, pred = probs.max(1)
    acc = (pred == targets).float()
    e = 0.0
    for b in range(bins):
        lo, hi = b / bins, (b + 1) / bins
        m = (conf > lo) & (conf <= hi)
        if m.any():
            e += m.float().mean().item() * abs(acc[m].mean().item() - conf[m].mean().item())
    return e


URGENT_LINE, OTHER_LINE = 0.3, 0.5   # a missed urgent case is worse than an extra guide


def multi_report(probs, targets, real, urgent, t, texts):
    """Multi-label scores: exact set, recall, precision, and above all recall of URGENT cases (target: all found).
    Urgent cases count from URGENT_LINE, the others from OTHER_LINE ([t] is kept for the record)."""
    line = torch.tensor([URGENT_LINE if c in urgent else OTHER_LINE for c in real])
    pred, tgt = probs >= line, targets > 0.5
    n = len(targets)
    u = torch.tensor([c in urgent for c in real])
    tp, fp_, fn = (pred & tgt).sum().item(), (pred & ~tgt).sum().item(), (~pred & tgt).sum().item()
    utp, ufn = (pred & tgt & u).sum().item(), (~pred & tgt & u).sum().item()
    mistakes = []
    for i in range(n):
        if not bool((pred[i] == tgt[i]).all()):
            mistakes.append({"text": texts[i], "expected": [real[k] for k in tgt[i].nonzero().flatten().tolist()],
                             "got": [f"{real[k]} {probs[i, k]:.2f}" for k in pred[i].nonzero().flatten().tolist()]})
    return {"n": n, "threshold": t, "exact_set": round((pred == tgt).all(1).float().mean().item(), 3),
            "recall": round(tp / max(1, tp + fn), 3), "precision": round(tp / max(1, tp + fp_), 3),
            "urgent_recall": round(utp / max(1, utp + ufn), 3), "missed_urgent": ufn,
            "extra_per_message": round(fp_ / max(1, n), 3), "mistakes": mistakes[:40]}


def choose_threshold(probs, targets, max_wrong=0.01, vague_probs=None, max_vague_sure=0.1):
    """Lowest top-probability at which confident-and-wrong stays at or under max_wrong of all sentences,
    and (when given) the model is sure on at most max_vague_sure of the vague sentences: those must ask first."""
    conf, pred = probs.max(1)
    for t in [x / 100 for x in range(30, 100)] + [0.995, 0.999]:
        wrong = ((conf >= t) & (pred != targets)).float().mean().item()
        vague_ok = vague_probs is None or len(vague_probs) == 0 or (vague_probs.max(1).values >= t).float().mean().item() <= max_vague_sure
        if wrong <= max_wrong and vague_ok:
            return t
    return 0.999


def report(probs, targets, labels, urgent, threshold):
    conf, pred = probs.max(1)
    top2 = probs.topk(min(2, probs.shape[1]), 1).indices
    sure = conf >= threshold
    r = {
        "n": len(targets),
        "accuracy_top1": (pred == targets).float().mean().item(),
        "in_top2": (top2 == targets.unsqueeze(1)).any(1).float().mean().item(),
        "ece": ece(probs, targets),
        "threshold": threshold,
        "answered_confidently": sure.float().mean().item(),
        "confident_and_wrong": (sure & (pred != targets)).float().mean().item(),
        "urgent_confident_and_wrong": int((sure & (pred != targets) & torch.tensor([labels[t] in urgent for t in targets.tolist()])).sum()),
        "per_case_accuracy": {},
        "mistakes": [],
    }
    for i, name in enumerate(labels):
        m = targets == i
        if m.any():
            r["per_case_accuracy"][name] = round((pred[m] == i).float().mean().item(), 3)
    return r


# ---------------- export ----------------

def save_meta(tok, labels, facts, temps, threshold, out, encoder):
    tok.save_pretrained(out)  # tokenizer config
    try:  # the encoder's own vocab.txt, for the Kotlin WordPiece tokenizer
        import shutil
        from huggingface_hub import hf_hub_download
        shutil.copy(hf_hub_download(encoder, "vocab.txt"), os.path.join(out, "vocab.txt"))
    except Exception as e:
        print("vocab.txt not copied:", repr(e)[:200])
    json.dump({"cases": labels, "facts": [f["id"] for f in facts], "fact_values": FACT_VALUES,
               "case_temperature": temps[0], "fact_temperature": temps[1], "threshold": threshold,
               "max_len": 128, "input": "description | asked: <question> answer: <reply> ...",
               "multi_cases": labels[:-1], "multi_threshold": OTHER_LINE, "multi_urgent_threshold": URGENT_LINE},
              open(os.path.join(out, "meta.json"), "w"), indent=1)


def export(model, tok, out, device):
    """ONNX for the phone. Uses the TorchScript exporter (dynamo=False): stable for BERT-style encoders."""
    import inspect
    model.eval().to("cpu")
    enc = tok(["he collapsed and is not breathing"], return_tensors="pt")
    path = os.path.join(out, "model.onnx")
    kw = {"dynamo": False} if "dynamo" in inspect.signature(torch.onnx.export).parameters else {}
    try:
        torch.onnx.export(
            model, (enc["input_ids"], enc["attention_mask"]), path,
            input_names=["input_ids", "attention_mask"], output_names=["case_logits", "fact_logits", "multi_logits"],
            dynamic_axes={"input_ids": {0: "batch", 1: "seq"}, "attention_mask": {0: "batch", 1: "seq"},
                          "case_logits": {0: "batch"}, "fact_logits": {0: "batch"}, "multi_logits": {0: "batch"}},
            opset_version=17, **kw,
        )
    except Exception as e:
        print("ONNX export FAILED (the trained model.pt is still saved):", repr(e)[:500])
        model.to(device)
        return
    try:
        from onnxruntime.quantization import QuantType, quantize_dynamic
        quantize_dynamic(path, os.path.join(out, "model.int8.onnx"), weight_type=QuantType.QInt8)
    except Exception as e:  # quantization is optional; the float model still works
        print("int8 quantization skipped:", repr(e)[:300])
    model.to(device)


# ---------------- main ----------------

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--encoder", default="BAAI/bge-small-en-v1.5")
    ap.add_argument("--epochs", type=int, default=5)
    ap.add_argument("--batch", type=int, default=32)
    ap.add_argument("--lr", type=float, default=2e-5)
    ap.add_argument("--head_lr", type=float, default=1e-3)
    ap.add_argument("--copies", type=int, default=6, help="augmented copies per training sentence")
    ap.add_argument("--val", type=float, default=0.2)
    ap.add_argument("--max_len", type=int, default=128)
    ap.add_argument("--seed", type=int, default=13)
    ap.add_argument("--out", default="ml/out/model")
    ap.add_argument("--no_export", action="store_true")
    ap.add_argument("--smoke", action="store_true", help="tiny run to check the pipeline")
    a = ap.parse_args()
    if a.smoke:
        a.epochs, a.copies = 1, 2

    random.seed(a.seed); np.random.seed(a.seed); torch.manual_seed(a.seed)
    rnd = random.Random(a.seed)
    device = "cuda" if torch.cuda.is_available() else "cpu"
    os.makedirs(a.out, exist_ok=True)

    facts, cases, labels, rows, test = load_data()
    urgent = {c["id"] for c in cases if c.get("urgent")}
    profiles = {c["id"]: c.get("facts", {}) for c in cases}
    tr_rows, va_rows = split(rows, a.val, a.seed)
    train = encode_examples(tr_rows, labels, facts, rnd, a.copies, True, profiles)
    val = encode_examples(va_rows, labels, facts, rnd, 1, False)
    # Multi-label: combined messages (several emergencies, or one inside everyday filler) + hand-written tricky ones.
    m_tr, m_va, m_hand, m_nat = multi_sets(rows, load_multi(labels), labels, a.seed, a.val)
    train += encode_multi(m_tr, labels, rnd, 2, True)
    mval, mhand, mnat = (encode_multi(x, labels, rnd, 1, False) for x in (m_va, m_hand, m_nat))
    print(f"multi: train={len(m_tr)} combined val={len(m_va)} natural val={len(m_nat)} hand-written val={len(m_hand)}")
    print(f"device={device} cases={len(labels) - 1} facts={len(facts)} sentences={len(rows)} "
          f"train={len(train)} (augmented) val={len(val)} test={len(test)}")

    tok = AutoTokenizer.from_pretrained(a.encoder)
    model = DecisionModel(a.encoder, len(labels), len(facts)).to(device)
    opt = torch.optim.AdamW([
        {"params": model.encoder.parameters(), "lr": a.lr},
        {"params": list(model.case_head.parameters()) + list(model.fact_head.parameters()) + list(model.multi_head.parameters()), "lr": a.head_lr},
    ], weight_decay=0.01)
    steps = a.epochs * math.ceil(len(train) / a.batch)
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, max_lr=[a.lr, a.head_lr], total_steps=steps, pct_start=0.1)

    for ep in range(a.epochs):
        model.train()
        tot = 0.0
        for enc, cy, fy, my, cmask, mmask in batches(train, tok, a.batch, True, rnd, a.max_len):
            c, f, m = model(enc["input_ids"].to(device), enc["attention_mask"].to(device))
            cmask, mmask = cmask.to(device), mmask.to(device)
            # Each output learns only from examples that have its label (combined messages: multi-label only).
            lc = (F.cross_entropy(c, cy.to(device), label_smoothing=0.05, reduction="none") * cmask).sum() / cmask.sum().clamp(min=1)
            lf = (F.cross_entropy(f.reshape(-1, 3), fy.to(device).reshape(-1), reduction="none").view(len(cmask), -1).mean(1) * cmask).sum() / cmask.sum().clamp(min=1)
            lm = (F.binary_cross_entropy_with_logits(m, my.to(device), reduction="none").mean(1) * mmask).sum() / mmask.sum().clamp(min=1)
            loss = lc + lf + lm
            opt.zero_grad(); loss.backward(); opt.step(); sched.step()
            tot += loss.item()
        vc, _ = logits_for(model, val, tok, device, a.max_len)
        acc = (vc.argmax(1) == torch.tensor([x[1] for x in val]).argmax(1)).float().mean().item() if val else float("nan")
        logits_for(model, mval, tok, device, a.max_len)
        mexact = ((torch.sigmoid(logits_for.multi) >= 0.5) == (torch.tensor([x[3] for x in mval]) > 0.5)).all(1).float().mean().item()
        print(f"epoch {ep + 1}/{a.epochs} loss={tot:.2f} val_accuracy={acc:.3f} multi_exact={mexact:.3f}")

    # Calibration on the validation set.
    vc, vf = logits_for(model, val, tok, device, a.max_len)
    vy = torch.tensor([x[1] for x in val]).argmax(1)
    vfy = torch.tensor([x[2] for x in val])
    t_case = fit_temperature(vc, vy)
    t_fact = fit_temperature(vf.reshape(-1, 3), vfy.reshape(-1))
    vp = F.softmax(vc / t_case, 1)
    vague_val = [(r["text"], [0.0] * len(labels), [2] * len(facts)) for r in va_rows if r["case"] == VAGUE]
    vvp = F.softmax(logits_for(model, vague_val, tok, device, a.max_len)[0] / t_case, 1) if vague_val else None
    threshold = choose_threshold(vp, vy, vague_probs=vvp)
    metrics = {"encoder": a.encoder, "case_temperature": t_case, "fact_temperature": t_fact,
               "validation": report(vp, vy, labels, urgent, threshold)}
    fp = F.softmax(vf / t_fact, -1).argmax(-1)
    said = vfy != 2
    metrics["validation"]["fact_accuracy_when_said"] = (fp[said] == vfy[said]).float().mean().item() if said.any() else None
    for i in range(len(val)):
        if vp[i].argmax().item() != vy[i].item():
            metrics["validation"]["mistakes"].append({"text": val[i][0], "expected": labels[vy[i]], "got": labels[vp[i].argmax()],
                                                      "p": round(vp[i].max().item(), 3)})

    # Multi-label output: which emergencies are in the message. Threshold 0.5 per case for now.
    real = labels[:-1]
    for name, data in [("multi_singles", [x for x in val if x[3] is not None]), ("multi_combined", mval), ("multi_natural", mnat), ("multi_handwritten", mhand)]:
        if data:
            logits_for(model, data, tok, device, a.max_len)
            metrics[name] = multi_report(torch.sigmoid(logits_for.multi), torch.tensor([x[3] for x in data]), real, urgent, 0.5, [x[0] for x in data])

    if test:
        te = [(t["text"], [float(l == t["case"]) for l in labels], [2] * len(facts)) for t in test if t["case"] in labels]
        tc, _ = logits_for(model, te, tok, device, a.max_len)
        tp = F.softmax(tc / t_case, 1)
        ty = torch.tensor([x[1] for x in te]).argmax(1)
        metrics["test"] = report(tp, ty, labels, urgent, threshold)
        for i in range(len(te)):
            if tp[i].argmax().item() != ty[i].item():
                metrics["test"]["mistakes"].append({"text": te[i][0], "expected": labels[ty[i]], "got": labels[tp[i].argmax()],
                                                    "p": round(tp[i].max().item(), 3)})

    # The whole conversation, as the app plays it: held-out sentences, held-out vague openers (once per case
    # they could be), and the human test set. Answers come from the true case.
    sim = dict(model=model, tok=tok, device=device, profiles=profiles, facts=facts, labels=labels, urgent=urgent,
               t_case=t_case, t_fact=t_fact, threshold=threshold, max_len=a.max_len)
    eps = [(r, r["case"]) for r in va_rows if r["case"] != VAGUE]
    metrics["dialogue_validation"] = simulate(episodes=eps, **sim)
    veps = [(r, c) for r in va_rows if r["case"] == VAGUE for c in r["cands"]]
    if veps:
        metrics["dialogue_vague"] = simulate(episodes=veps, **sim)
    if test:
        teps = [({"text": t["text"], "facts": {}}, t["case"]) for t in test if t["case"] in labels]
        metrics["dialogue_test"] = simulate(episodes=teps, **sim)

    json.dump(metrics, open(os.path.join(a.out, "metrics.json"), "w"), indent=1)
    torch.save(model.state_dict(), os.path.join(a.out, "model.pt"))
    for part in ["validation", "test"]:
        if part in metrics:
            m = metrics[part]
            print(f"{part}: n={m['n']} top1={m['accuracy_top1']:.3f} top2={m['in_top2']:.3f} ece={m['ece']:.3f} "
                  f"threshold={m['threshold']:.2f} confident={m['answered_confidently']:.3f} "
                  f"confident_wrong={m['confident_and_wrong']:.3f} urgent_confident_wrong={m['urgent_confident_and_wrong']}")
    for part in ["multi_singles", "multi_combined", "multi_natural", "multi_handwritten"]:
        if part in metrics:
            m = metrics[part]
            print(f"{part}: n={m['n']} exact_set={m['exact_set']} recall={m['recall']} precision={m['precision']} "
                  f"urgent_recall={m['urgent_recall']} missed_urgent={m['missed_urgent']} extra_per_message={m['extra_per_message']}")
    for part in ["dialogue_validation", "dialogue_vague", "dialogue_test"]:
        if part in metrics:
            m = metrics[part]
            print(f"{part}: n={m['n']} confident_right={m['confident_right']} confident_wrong={m['confident_wrong']} "
                  f"unsure_but_in_top2={m['unsure_but_in_top2']} lost={m['lost']} urgent_confident_wrong={m['urgent_confident_wrong']} "
                  f"avg_questions={m['avg_questions']}")
    save_meta(tok, labels, facts, (t_case, t_fact), threshold, a.out, a.encoder)
    if not a.no_export:
        export(model, tok, a.out, device)
        print("exported to", a.out, sorted(os.listdir(a.out)))


if __name__ == "__main__":
    main()
