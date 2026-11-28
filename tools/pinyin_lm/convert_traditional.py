#!/usr/bin/env python3
"""Derive the Traditional-Chinese training inputs from the Simplified ones.

Pinyin readings are script independent, so the lexicon keeps its readings and
only the word text changes. Conversion is per corpus token (jieba already cut
at word level), which lets OpenCC apply its Taiwan phrase mappings
(软件 -> 軟體). Words that collapse to the same Traditional text merge.
"""
import os

import opencc


def convert_traditional(work_dir, out_dir, config="s2twp"):
    """work_dir holds counts.tsv, seg.txt and lexicon.tsv."""
    cc = opencc.OpenCC(config)
    os.makedirs(out_dir, exist_ok=True)

    convert = {}

    def conv(w):
        r = convert.get(w)
        if r is None:
            r = convert[w] = cc.convert(w)
        return r

    merged = {}
    with open(os.path.join(work_dir, "lexicon.tsv"), encoding="utf-8") as f:
        for line in f:
            w, readings = line.rstrip("\n").split("\t")
            t = conv(w)
            have = merged.setdefault(t, [])
            for r in readings.split("|"):
                if r not in have:
                    have.append(r)
    with open(os.path.join(out_dir, "lexicon.tsv"), "w", encoding="utf-8") as out:
        for t, rs in merged.items():
            out.write(t + "\t" + "|".join(rs) + "\n")

    with open(os.path.join(work_dir, "counts.tsv"), encoding="utf-8") as f:
        for line in f:
            conv(line.split("\t", 1)[0])
    with open(os.path.join(work_dir, "seg.txt"), encoding="utf-8") as src, \
            open(os.path.join(out_dir, "seg.txt"), "w", encoding="utf-8") as dst:
        for line in src:
            dst.write(" ".join(conv(t) for t in line.split()))
            dst.write("\n")
