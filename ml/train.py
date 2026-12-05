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


def with_answers(row, facts_by_id, rnd, max_q=3):
    """A dialogue state: the description plus 0-3 answered questions, as the app will feed it after asking.
    Answers come from the case profile, so the model learns to use them. Returns (text, fact labels)."""
    labels = dict(row["facts"])
    text = row["text"]
    unknown = [f for f, v in row["profile"].items() if f not in labels and f in facts_by_id]
    rnd.shuffle(unknown)
    for f in unknown[: rnd.randint(0, min(max_q, len(unknown)))]:
        v = row["profile"][f]
        reply = v if rnd.random() < 0.7 else rnd.choice({"yes": ["yeah", "yes he is", "yep"], "no": ["no", "nope", "not at all"]}[v])
        text += f" | asked: {facts_by_id[f]['question']} answer: {reply}"
        labels[f] = v
    return text, labels


def encode_examples(rows, labels, facts, rnd, copies, train):
    fid = [f["id"] for f in facts]
    fby = {f["id"]: f for f in facts}
    out = []
    for r in rows:
        n = copies if train else 1
        for k in range(n):
            if train:
                text, fl = with_answers(r, fby, rnd)
                if k > 0:
                    text = noisy(text, rnd)
            else:
                text, fl = r["text"], r["facts"]
            out.append((text, labels.index(r["case"]), [FACT_VALUES.index(fl.get(f, "not_said")) for f in fid]))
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
        self.n_facts = n_facts

    def forward(self, input_ids, attention_mask):
        hs = self.encoder(input_ids=input_ids, attention_mask=attention_mask).last_hidden_state
        m = attention_mask.unsqueeze(-1).to(hs.dtype)
        pooled = (hs * m).sum(1) / m.sum(1).clamp(min=1e-6)       # mean pooling
        pooled = self.dropout(pooled)
        return self.case_head(pooled), self.fact_head(pooled).view(-1, self.n_facts, 3)


def batches(data, tok, bs, shuffle, rnd, max_len):
    idx = list(range(len(data)))
    if shuffle:
        rnd.shuffle(idx)
    for i in range(0, len(idx), bs):
        b = [data[j] for j in idx[i:i + bs]]
        enc = tok([x[0] for x in b], padding=True, truncation=True, max_length=max_len, return_tensors="pt")
        yield enc, torch.tensor([x[1] for x in b]), torch.tensor([x[2] for x in b])


@torch.no_grad()
def logits_for(model, data, tok, device, max_len, bs=64):
    model.eval()
    cl, fl = [], []
    for enc, _, _ in batches(data, tok, bs, False, None, max_len):
        c, f = model(enc["input_ids"].to(device), enc["attention_mask"].to(device))
        cl.append(c.float().cpu()); fl.append(f.float().cpu())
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


def choose_threshold(probs, targets, max_wrong=0.01):
    """Lowest top-probability at which confident-and-wrong stays at or under max_wrong of all sentences."""
    conf, pred = probs.max(1)
    for t in [x / 100 for x in range(30, 100)]:
        wrong = ((conf >= t) & (pred != targets)).float().mean().item()
        if wrong <= max_wrong:
            return t
    return 0.99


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
               "max_len": 128, "input": "description | asked: <question> answer: <reply> ..."},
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
            input_names=["input_ids", "attention_mask"], output_names=["case_logits", "fact_logits"],
            dynamic_axes={"input_ids": {0: "batch", 1: "seq"}, "attention_mask": {0: "batch", 1: "seq"},
                          "case_logits": {0: "batch"}, "fact_logits": {0: "batch"}},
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
    tr_rows, va_rows = split(rows, a.val, a.seed)
    train = encode_examples(tr_rows, labels, facts, rnd, a.copies, True)
    val = encode_examples(va_rows, labels, facts, rnd, 1, False)
    print(f"device={device} cases={len(labels) - 1} facts={len(facts)} sentences={len(rows)} "
          f"train={len(train)} (augmented) val={len(val)} test={len(test)}")

    tok = AutoTokenizer.from_pretrained(a.encoder)
    model = DecisionModel(a.encoder, len(labels), len(facts)).to(device)
    opt = torch.optim.AdamW([
        {"params": model.encoder.parameters(), "lr": a.lr},
        {"params": list(model.case_head.parameters()) + list(model.fact_head.parameters()), "lr": a.head_lr},
    ], weight_decay=0.01)
    steps = a.epochs * math.ceil(len(train) / a.batch)
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, max_lr=[a.lr, a.head_lr], total_steps=steps, pct_start=0.1)

    for ep in range(a.epochs):
        model.train()
        tot = 0.0
        for enc, cy, fy in batches(train, tok, a.batch, True, rnd, a.max_len):
            c, f = model(enc["input_ids"].to(device), enc["attention_mask"].to(device))
            loss = F.cross_entropy(c, cy.to(device), label_smoothing=0.05) + \
                F.cross_entropy(f.reshape(-1, 3), fy.to(device).reshape(-1))
            opt.zero_grad(); loss.backward(); opt.step(); sched.step()
            tot += loss.item()
        vc, _ = logits_for(model, val, tok, device, a.max_len)
        acc = (vc.argmax(1) == torch.tensor([x[1] for x in val])).float().mean().item() if val else float("nan")
        print(f"epoch {ep + 1}/{a.epochs} loss={tot:.2f} val_accuracy={acc:.3f}")

    # Calibration on the validation set.
    vc, vf = logits_for(model, val, tok, device, a.max_len)
    vy = torch.tensor([x[1] for x in val])
    vfy = torch.tensor([x[2] for x in val])
    t_case = fit_temperature(vc, vy)
    t_fact = fit_temperature(vf.reshape(-1, 3), vfy.reshape(-1))
    vp = F.softmax(vc / t_case, 1)
    threshold = choose_threshold(vp, vy)
    metrics = {"encoder": a.encoder, "case_temperature": t_case, "fact_temperature": t_fact,
               "validation": report(vp, vy, labels, urgent, threshold)}
    fp = F.softmax(vf / t_fact, -1).argmax(-1)
    said = vfy != 2
    metrics["validation"]["fact_accuracy_when_said"] = (fp[said] == vfy[said]).float().mean().item() if said.any() else None
    for i in range(len(val)):
        if vp[i].argmax().item() != vy[i].item():
            metrics["validation"]["mistakes"].append({"text": val[i][0], "expected": labels[vy[i]], "got": labels[vp[i].argmax()],
                                                      "p": round(vp[i].max().item(), 3)})

    if test:
        te = [(t["text"], labels.index(t["case"]), [2] * len(facts)) for t in test if t["case"] in labels]
        tc, _ = logits_for(model, te, tok, device, a.max_len)
        tp = F.softmax(tc / t_case, 1)
        ty = torch.tensor([x[1] for x in te])
        metrics["test"] = report(tp, ty, labels, urgent, threshold)
        for i in range(len(te)):
            if tp[i].argmax().item() != ty[i].item():
                metrics["test"]["mistakes"].append({"text": te[i][0], "expected": labels[ty[i]], "got": labels[tp[i].argmax()],
                                                    "p": round(tp[i].max().item(), 3)})

    json.dump(metrics, open(os.path.join(a.out, "metrics.json"), "w"), indent=1)
    torch.save(model.state_dict(), os.path.join(a.out, "model.pt"))
    for part in ["validation", "test"]:
        if part in metrics:
            m = metrics[part]
            print(f"{part}: n={m['n']} top1={m['accuracy_top1']:.3f} top2={m['in_top2']:.3f} ece={m['ece']:.3f} "
                  f"threshold={m['threshold']:.2f} confident={m['answered_confidently']:.3f} "
                  f"confident_wrong={m['confident_and_wrong']:.3f} urgent_confident_wrong={m['urgent_confident_and_wrong']}")
    save_meta(tok, labels, facts, (t_case, t_fact), threshold, a.out, a.encoder)
    if not a.no_export:
        export(model, tok, a.out, device)
        print("exported to", a.out, sorted(os.listdir(a.out)))


if __name__ == "__main__":
    main()
