#!/usr/bin/env python3
"""Measure how well a Pinyin model converts typed pinyin back to text.

  evaluate.py make testset.tsv [--size N] [--source fineweb|lccc]
  evaluate.py run testset.tsv model.dat [model.dat ...] [--script hans|hant]
                  [--context]

`make` samples the second part of a clause, with the first part as context, and writes pinyin<TAB>text<TAB>context, from FineWeb-2 (web text) or
the LCCC test split (chat; the training code only reads LCCC's train split).
Keep FineWeb-2 out of training: a model scores higher on text it has seen, so models
trained on different corpora are only comparable on text none of them saw. The
test set is fixed once; rerun `run` on every candidate model.

`run` decodes each pinyin string with no context (as a user starting a
sentence would), or with --context, after the clause that preceded it in the
same text (as a user mid-sentence would, since the keyboard passes the text
before the cursor to the decoder). It reports, per model, the share of lines whose full-length
top-1 / top-5 candidate equals the reference, the character accuracy of the
top-1 (LCS / reference length), and decode latency.

The reference pinyin comes from pypinyin, so a heteronym it misreads counts
against every model equally; compare models with each other, not with 100%.
"""
import argparse
import os
import random
import statistics
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
FINEWEB = ("HuggingFaceFW/fineweb-2", "cmn_Hani")
MIN_CHARS, MAX_CHARS = 4, 12
MIN_CONTEXT, MAX_CONTEXT = 2, 20
PER_DOC = 2
MIN_LANG_SCORE = 0.95


def texts(source):
    """Yield documents or utterances the training code never reads."""
    from datasets import load_dataset

    if source == "lccc":
        ds = load_dataset("silver/lccc", revision="refs/convert/parquet",
                          data_files={"test": "base/test/*.parquet"}, split="test")
        for r in ds:
            for u in r["dialog"]:
                yield u.replace(" ", "")
        return
    # Streaming returns the same leading documents every time, which keeps the
    # test set reproducible without downloading the corpus.
    for doc in load_dataset(*FINEWEB, split="train", streaming=True):
        if doc["language_score"] >= MIN_LANG_SCORE:
            yield doc["text"]


def make(out_path, size, seed, source):
    import jieba
    from pypinyin import Style, lazy_pinyin

    from build_lexicon import SYLLABLE_FIXUPS, load_rawdict
    from prepare_corpus import HAN_RUN, to_simplified

    _, valid = load_rawdict(os.path.join(HERE, "rawdict.txt"))
    rng = random.Random(seed)
    seen, rows = set(), []
    for text in texts(source):
        if len(rows) >= size:
            break
        runs = [r for r in HAN_RUN.findall(to_simplified(text))
                if MIN_CHARS + MIN_CONTEXT <= len(r) <= MAX_CONTEXT + MAX_CHARS]
        rng.shuffle(runs)
        for clause in runs[:PER_DOC]:
            # The decoder only reads context up to the last punctuation, so
            # context must come from the same clause: split it at a word
            # boundary into text already typed and the text still to type.
            words = list(jieba.cut(clause, HMM=False))
            splits = [k for k in range(1, len(words))
                      if len("".join(words[:k])) >= MIN_CONTEXT
                      and MIN_CHARS <= len("".join(words[k:])) <= MAX_CHARS]
            if not splits:
                continue
            k = rng.choice(splits)
            context, run = "".join(words[:k])[-MAX_CONTEXT:], "".join(words[k:])
            if run in seen:
                continue
            sylls = [SYLLABLE_FIXUPS.get(s, s)
                     for s in lazy_pinyin(run, style=Style.NORMAL, v_to_u=False)]
            if len(sylls) != len(run) or not all(s in valid for s in sylls):
                continue
            seen.add(run)
            rows.append(("".join(sylls), run, context))
    with open(out_path, "w", encoding="utf-8") as f:
        for py, text, context in rows[:size]:
            f.write(f"{py}\t{text}\t{context}\n")
    print(f"{len(rows[:size])} test lines -> {out_path}")


def build_cli(out_dir):
    exe = os.path.join(out_dir, "pinyin_cli")
    subprocess.run([os.environ.get("CXX", "c++"), "-O2", "-std=c++17", "-o", exe,
                    os.path.join(HERE, "pinyin_cli.cpp"),
                    os.path.join(HERE, "..", "..", "native", "pinyin", "hmm",
                                 "decoder.cpp")],
                   check=True, stderr=subprocess.DEVNULL)
    return exe


def lcs(a, b):
    prev = [0] * (len(b) + 1)
    for x in a:
        cur = [0]
        for j, y in enumerate(b):
            cur.append(prev[j] + 1 if x == y else max(prev[j + 1], cur[j]))
        prev = cur
    return prev[-1]


def parse(output):
    """Yield (ms, [(text, consumed)]) per input line of pinyin_cli output."""
    entry = None
    for line in output.splitlines():
        if line.startswith("  "):
            text, _, rest = line.strip().rpartition(" [")
            entry[1].append((text, int(rest.rstrip("]"))))
        else:
            if entry:
                yield entry
            ms = float(line.rpartition("(")[2].split(" ms")[0])
            entry = (ms, [])
    if entry:
        yield entry


def evaluate(cli, model, cases, use_context):
    # Fields have no tabs or newlines, so one process decodes the whole set.
    stdin = "".join(py + ("\t" + ctx if use_context and ctx else "") + "\n"
                    for py, _, ctx in cases)
    out = subprocess.run([cli, model], input=stdin, capture_output=True,
                         text=True, check=True).stdout
    top1 = top5 = chars = ref_chars = missing = 0
    times = []
    for (py, ref, _), (ms, cands) in zip(cases, parse(out), strict=True):
        times.append(ms)
        ref_chars += len(ref)
        full = [t for t, consumed in cands if consumed == len(py)]
        if not full:
            missing += 1
            continue
        top1 += full[0] == ref
        top5 += ref in full[:5]
        chars += lcs(full[0], ref)
    n = len(cases)
    times.sort()
    return {"top-1": top1 / n, "top-5": top5 / n, "char acc": chars / ref_chars,
            "no full match": missing / n, "mean ms": statistics.fmean(times),
            "p95 ms": times[int(0.95 * (n - 1))]}


def run(testset, models, script, use_context):
    cases = []
    for line in open(testset, encoding="utf-8"):
        if line.strip():
            py, text, *rest = line.rstrip("\n").split("\t")
            cases.append((py, text, rest[0] if rest else ""))
    if script == "hant":
        import opencc
        cc = opencc.OpenCC("s2twp")
        cases = [(py, cc.convert(text), cc.convert(ctx)) for py, text, ctx in cases]
    with tempfile.TemporaryDirectory() as tmp:
        cli = build_cli(tmp)
        results = {m: evaluate(cli, m, cases, use_context) for m in models}
    with_ctx = sum(1 for *_, ctx in cases if ctx)
    print(f"{len(cases)} lines, script={script}, "
          + (f"context on {with_ctx} lines" if use_context else "no context"))
    names = [os.path.basename(m) for m in models]
    width = max(len(n) for n in names + ["metric"]) + 2
    print("metric".ljust(15) + "".join(n.rjust(width) for n in names))
    for key in next(iter(results.values())):
        pct = key not in ("mean ms", "p95 ms")
        cells = [f"{r[key] * 100:.2f}%" if pct else f"{r[key]:.2f}"
                 for r in results.values()]
        print(key.ljust(15) + "".join(c.rjust(width) for c in cells))


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    m = sub.add_parser("make")
    m.add_argument("out")
    m.add_argument("--size", type=int, default=5000)
    m.add_argument("--seed", type=int, default=0)
    m.add_argument("--source", choices=("fineweb", "lccc"), default="fineweb")
    r = sub.add_parser("run")
    r.add_argument("testset")
    r.add_argument("models", nargs="+")
    r.add_argument("--script", choices=("hans", "hant"), default="hans")
    r.add_argument("--context", action="store_true",
                   help="give the decoder the preceding clause as context")
    args = ap.parse_args()
    if args.cmd == "make":
        make(args.out, args.size, args.seed, args.source)
    else:
        run(args.testset, args.models, args.script, args.context)


if __name__ == "__main__":
    sys.exit(main())
