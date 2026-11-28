"""Segment the training corpora into Han-only, space-separated sentences.

Wikipedia gives broad vocabulary; LCCC (Weibo/Douban chat) adds the short
colloquial phrases that encyclopedic text lacks. Every maximal run of Han
characters becomes one sentence: users never type punctuation, digits or Latin
text inside a pinyin composition, so n-grams must not span them.

Before segmenting, Wikipedia is cut down to its prose. Headings, list items,
tables and the reference sections hold no sentences, and bot-written stubs
repeat the same clause tens of thousands of times (于时的人口数量为人); left
in, they look like the most common phrases in the language.

Writes <out>/seg.txt (one sentence per line) and <out>/counts.tsv
(word<TAB>count).
"""
import collections
import multiprocessing
import os
import re
from itertools import batched

import jieba
import opencc
from datasets import load_dataset

HAN_RUN = re.compile(r"[㐀-䶿一-鿿]+")
MIN_SENTENCE_CHARS = 2
CHUNK = 200
BATCH_CHUNKS = 256
WIKI = ("wikimedia/wikipedia", "20231101.zh")
LCCC = "silver/lccc"

# Everything from the first of these headings on is citations, links and
# category names.
WIKI_TAIL_HEADINGS = frozenset({
    "参考", "参考文献", "参考资料", "参考来源", "资料来源", "来源", "引用",
    "注释", "脚注", "参见", "参看", "另见", "相关条目", "外部链接", "外部连结",
    "延伸阅读", "扩展阅读", "书目",
})
# Headings, list items and table rows rarely carry clause punctuation.
PROSE = re.compile(r"[，。！？；]")
TABLE_ROW = ("|", "!", "{|")
# MediaWiki language conversion: -{text}-, -{zh-hans:a;zh-hant:b}-, or a
# flagged -{H|...}- rule that defines a conversion and renders nothing.
CONVERSION = re.compile(r"-\{(.*?)\}-")
CONVERSION_VARIANT = re.compile(r"(zh-[a-z]+)\s*:\s*([^;]*)")
SIMPLIFIED_VARIANTS = ("zh-hans", "zh-cn", "zh-sg", "zh-my")
# Stub templates repeat whole clauses thousands of times (的 时区 为). The cap
# still lets a real phrase (中华人民共和国成立后) clear the n-gram count
# cutoff, and the one- and two-word clauses that open many sentences (此外,
# 与此同时) are never capped.
MIN_DEDUP_WORDS = 3
MAX_CLAUSE_REPEATS = 10
# Laughter and emphasis (哈哈哈哈哈) vary in length at random; capping the
# run keeps them one n-gram instead of many rare ones.
REPEATED_CHAR = re.compile(r"(.)\1{3,}")


_t2s = None


def to_simplified(text):
    global _t2s
    if _t2s is None:
        _t2s = opencc.OpenCC("t2s")
    return _t2s.convert(text)


def resolve_conversion(m):
    body = m.group(1)
    flags, sep, rest = body.partition("|")
    if sep and re.fullmatch(r"[A-Za-z;\s-]+", flags):
        if "H" in flags or "-" in flags:
            return ""
        body = rest
    variants = dict(CONVERSION_VARIANT.findall(body))
    if not variants:
        return body
    for v in SIMPLIFIED_VARIANTS:
        if v in variants:
            return variants[v]
    return next(iter(variants.values()))


def wiki_prose(text):
    text = CONVERSION.sub(resolve_conversion, text)
    kept = []
    for line in text.split("\n"):
        line = line.strip()
        if line in WIKI_TAIL_HEADINGS:
            break
        if PROSE.search(line) and not line.startswith(TABLE_ROW):
            kept.append(line)
    return "\n".join(kept)


def segment(text):
    sentences = []
    for run in HAN_RUN.findall(text):
        run = REPEATED_CHAR.sub(r"\1\1\1", run)
        if len(run) < MIN_SENTENCE_CHARS:
            continue
        sentences.append([w for w in jieba.cut(run, HMM=False) if w.strip()])
    return sentences


def work(docs):
    """docs are (is_wiki, text) pairs. Returns (lines, dedup_lines): the
    Wikipedia clauses that could be template text come back apart so the
    caller can drop repeats across the whole corpus."""
    lines, dedup_lines = [], []
    for is_wiki, text in docs:
        # zhwiki stores one article in mixed scripts; unnormalized, 数学 and
        # 數學 would be counted as different words. Its headings are matched
        # in Simplified too.
        text = to_simplified(text)
        if is_wiki:
            text = wiki_prose(text)
        for toks in segment(text):
            line = " ".join(toks)
            if is_wiki and len(toks) >= MIN_DEDUP_WORDS:
                dedup_lines.append(line)
            else:
                lines.append(line)
    return lines, dedup_lines


def wikipedia_texts(limit):
    ds = load_dataset(*WIKI, split="train")
    for i, r in enumerate(ds):
        if limit and i >= limit:
            return
        yield True, r["text"]


def lccc_texts(dialogs):
    # The Hub's lccc repo is a loading script, which datasets 5.x refuses to
    # run; its auto-converted parquet branch carries the same data.
    ds = load_dataset(LCCC, revision="refs/convert/parquet",
                      data_files={"train": "base/train/*.parquet"},
                      split="train", streaming=True)
    # Weibo chat is full of verbatim repeats (哈哈哈); counting each would make
    # them look like the language.
    seen = set()
    for i, r in enumerate(ds):
        if i >= dialogs:
            return
        for u in r["dialog"]:
            if u not in seen:
                seen.add(u)
                # LCCC pre-tokenizes with spaces, which would hide the real
                # word boundaries from jieba.
                yield False, u.replace(" ", "")


def chunked(texts):
    return map(list, batched(texts, CHUNK))


def prepare(out_dir, wiki_limit=0, lccc_dialogs=2_500_000):
    """Limits are in records; 0 means all of Wikipedia."""
    os.makedirs(out_dir, exist_ok=True)
    jieba.initialize()

    def texts():
        yield from wikipedia_texts(wiki_limit)
        yield from lccc_texts(lccc_dialogs)

    total = collections.Counter()
    # Hashes, not the clauses themselves, keep tens of millions in memory.
    seen = collections.Counter()
    repeats = 0
    with multiprocessing.Pool() as pool, \
            open(os.path.join(out_dir, "seg.txt"), "w", encoding="utf-8") as out:
        # Pool.imap would pull the generator on its feeder thread, where the
        # Hub's streaming iterator deadlocks; read it here and hand out batches.
        for batch in batched(chunked(texts()), BATCH_CHUNKS):
            for lines, dedup_lines in pool.map(work, batch):
                for line in dedup_lines:
                    h = hash(line)
                    if seen[h] >= MAX_CLAUSE_REPEATS:
                        repeats += 1
                    else:
                        seen[h] += 1
                        lines.append(line)
                if lines:
                    text = "\n".join(lines)
                    total.update(text.split())
                    out.write(text)
                    out.write("\n")
    print(f"dropped {repeats} repeated Wikipedia clauses")

    with open(os.path.join(out_dir, "counts.tsv"), "w", encoding="utf-8") as f:
        for w, c in total.most_common():
            f.write(f"{w}\t{c}\n")
