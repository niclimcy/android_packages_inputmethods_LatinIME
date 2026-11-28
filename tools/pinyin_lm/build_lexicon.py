#!/usr/bin/env python3
"""Build the pronunciation lexicon consumed by lmbuild.

Words come from the segmented corpus (frequent ones) plus the legacy PinyinIME
dictionary, so every character the old engine could type stays typable.
Readings: the legacy dictionary's readings, plus pypinyin's context-aware
reading for corpus words.

Output (lexicon.tsv): text<TAB>reading[|reading...], readings being
space-separated toneless syllables. Line order is word-id order (descending
corpus count).
"""
import collections

from pypinyin import Style, lazy_pinyin, pinyin

# pypinyin writes ü as v even before e; the dictionary (and users) type "lue".
SYLLABLE_FIXUPS = {"lve": "lue", "nve": "nue"}


def load_rawdict(path):
    """Returns ({word: {reading: frequency}}, syllable inventory)."""
    readings = collections.defaultdict(dict)
    syllables = set()
    with open(path, encoding="utf-8") as f:
        for line in f:
            parts = line.split()
            if len(parts) < 4:
                continue
            word, sylls = parts[0], tuple(parts[3:])
            if len(sylls) != len(word):
                continue
            syllables.update(sylls)
            readings[word][sylls] = readings[word].get(sylls, 0) + float(parts[1])
    return readings, syllables


def normalize(sylls, valid):
    sylls = tuple(SYLLABLE_FIXUPS.get(s, s) for s in sylls)
    return sylls if all(s in valid for s in sylls) else None


def build_lexicon(rawdict, counts_path, out_path, min_count=10, max_len=6,
                  min_reading_share=0.015):
    raw, valid = load_rawdict(rawdict)
    counts = {}
    with open(counts_path, encoding="utf-8") as f:
        for line in f:
            w, c = line.rstrip("\n").split("\t")
            counts[w] = int(c)

    words = [w for w, c in counts.items()
             if c >= min_count and len(w) <= max_len]
    seen = set(words)
    # Dictionary entries absent from the corpus go last, keeping them typable.
    words += sorted(w for w in raw if w not in seen)
    words.sort(key=lambda w: -counts.get(w, 0))

    kept = 0
    with open(out_path, "w", encoding="utf-8") as out:
        for w in words:
            freqs = raw.get(w, {})
            readings = list(freqs)
            # The model scores a word, not a word in one reading, so a frequent
            # character wins wherever it is listed: 的 for "di", 会 for "kuai".
            # Readings it only takes inside words (目的, 会计) are kept by those
            # words' own entries.
            if len(w) == 1 and freqs:
                total = sum(freqs.values())
                readings = [r for r, f in freqs.items() if f >= min_reading_share * total]
            # pypinyin's heteronym lists include rare readings (有 -> wei); a frequent
            # character would then win at that syllable. Characters the curated
            # dictionary already covers keep only its readings.
            if len(w) == 1:
                if not readings:
                    for s in pinyin(w, style=Style.NORMAL, heteronym=True, v_to_u=False)[0]:
                        r = normalize((s,), valid)
                        if r and r not in readings:
                            readings.append(r)
            else:
                r = normalize(tuple(lazy_pinyin(w, style=Style.NORMAL, v_to_u=False)), valid)
                if r and len(r) == len(w) and r not in readings:
                    readings.append(r)
            if not readings:
                continue
            out.write(w + "\t" + "|".join(" ".join(r) for r in readings) + "\n")
            kept += 1
    print(f"{kept} words")
