"""
Compare saved decision models (ONNX) on the same three tests, so a new model only replaces the old one if it is
not weaker at anything the old one did well.

    python ml/compare.py ml/models/v1-softmax path/to/new-model-folder

Each folder needs model.int8.onnx (or model.onnx) and meta.json. The tests are rebuilt from ml/data with the same
seed as train.py, so the held-out sentences are the ones neither model trained on.

 1. single: the held-out single-case sentences. Top-1 accuracy, how often it is sure (>= 0.85), sure-and-wrong.
 2. vague:  the held-out vague openers ("he collapsed"). How often it is sure anyway (should be rare).
 3. multi:  held-out messages with several emergencies (combined + hand-written). Which emergencies it finds.
    A model with a multi-label output uses it (sigmoid >= its threshold). A softmax-only model gets its best chance:
    every case at 0.30 or more.
"""
import json, os, sys

import numpy as np
import onnxruntime as ort
from transformers import AutoTokenizer

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from train import NONE, VAGUE, load_data, load_multi, multi_sets, split  # noqa: E402

SURE = 0.85


def load(folder):
    meta = json.load(open(os.path.join(folder, "meta.json")))
    path = os.path.join(folder, "model.int8.onnx")
    if not os.path.exists(path):
        path = os.path.join(folder, "model.onnx")
    return meta, ort.InferenceSession(path, providers=["CPUExecutionProvider"])


def run(meta, sess, tok, texts):
    names = [o.name for o in sess.get_outputs()]
    cases, multis = [], []
    for t in texts:
        e = tok([t], truncation=True, max_length=128, return_tensors="np")
        out = dict(zip(names, sess.run(None, {"input_ids": e["input_ids"].astype("int64"),
                                              "attention_mask": e["attention_mask"].astype("int64")})))
        c = out["case_logits"][0] / meta["case_temperature"]
        p = np.exp(c - c.max()); p /= p.sum()
        cases.append(p)
        multis.append(1 / (1 + np.exp(-out["multi_logits"][0])) if "multi_logits" in out else None)
    return np.array(cases), multis


URGENT_LINE = 0.3   # same lines for every model with a multi-label output, so the comparison is fair


def found(meta, p, m, urgent=frozenset()):
    if m is not None:
        return {c for c, x in zip(meta["multi_cases"], m) if x >= (URGENT_LINE if c in urgent else 0.5)}
    return {meta["cases"][k] for k in range(len(p)) if p[k] >= 0.30 and meta["cases"][k] != NONE}


def evaluate(folder, seed=13, val=0.2):
    meta, sess = load(folder)
    tok = AutoTokenizer.from_pretrained(meta.get("encoder", "BAAI/bge-small-en-v1.5"))
    facts, cases, labels, rows, _ = load_data()
    urgent = {c["id"] for c in cases if c.get("urgent")}
    _, va_rows = split(rows, val, seed)
    singles = [r for r in va_rows if r["case"] != VAGUE]
    vague = [r for r in va_rows if r["case"] == VAGUE]
    _, m_va, m_hand, m_nat = multi_sets(rows, load_multi(labels), labels, seed, val)
    res = {}

    p, _ = run(meta, sess, tok, [r["text"] for r in singles])
    top = [meta["cases"][i] for i in p.argmax(1)]
    sure = p.max(1) >= SURE
    right = np.array([t == r["case"] for t, r in zip(top, singles)])
    res["single"] = {"n": len(singles), "top1": round(right.mean(), 3), "sure": round(sure.mean(), 3),
                     "sure_and_wrong": round((sure & ~right).mean(), 3)}

    p, _ = run(meta, sess, tok, [r["text"] for r in vague])
    res["vague"] = {"n": len(vague), "sure_anyway": round((p.max(1) >= SURE).mean(), 3) if len(vague) else None}

    for name, msgs in [("multi_combined", m_va), ("multi_natural", m_nat), ("multi_handwritten", m_hand)]:
        p, ms = run(meta, sess, tok, [m["text"] for m in msgs])
        tp = fp = fn = utp = ufn = exact = 0
        misses = []
        for m, pi, mi in zip(msgs, p, ms):
            got, want = found(meta, pi, mi, urgent), set(m["cases"])
            tp += len(got & want); fp += len(got - want); fn += len(want - got)
            utp += len({c for c in got & want if c in urgent}); ufn += len({c for c in want - got if c in urgent})
            exact += got == want
            if got != want:
                misses.append(f"want {sorted(want)} got {sorted(got)} | {m['text'][:110]}")
        res[name] = {"n": len(msgs), "exact_set": round(exact / max(1, len(msgs)), 3), "recall": round(tp / max(1, tp + fn), 3),
                     "precision": round(tp / max(1, tp + fp), 3), "urgent_recall": round(utp / max(1, utp + ufn), 3),
                     "missed_urgent": ufn, "extra_per_message": round(fp / max(1, len(msgs)), 3), "misses": misses}
    return res


if __name__ == "__main__":
    folders = sys.argv[1:] or ["ml/models/v1-softmax"]
    results = {f: evaluate(f) for f in folders}
    keys = ["single", "vague", "multi_combined", "multi_natural", "multi_handwritten"]
    for k in keys:
        print(f"\n== {k}")
        for f, r in results.items():
            print(f"  {os.path.basename(f.rstrip('/')):<22}", {a: b for a, b in r[k].items() if a != "misses"})
    for f, r in results.items():
        print(f"\n== misses on hand-written multi-emergency messages: {os.path.basename(f.rstrip('/'))}")
        for line in r["multi_handwritten"]["misses"]:
            print("   ", line)
