#!/usr/bin/env python3
"""Builds the downloadable Pinyin language models, end to end.

  build_model.py out_dir [--cutoff N] [--prune X] [--lccc-dialogs N]
                 [--wiki-limit N]

Downloads the corpora from Hugging Face (cached by `datasets`), then writes
out_dir/zh_hans.dat (Simplified) and out_dir/zh_hant.dat (Traditional, OpenCC
s2twp). Needs: python3 with datasets, jieba, pypinyin, opencc; a C++17
compiler.
"""
import argparse
import os
import subprocess

from build_lexicon import build_lexicon
from convert_traditional import convert_traditional
from prepare_corpus import prepare

HERE = os.path.dirname(os.path.abspath(__file__))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out_dir")
    ap.add_argument("--cutoff", type=int, default=2,
                    help="minimum bigram/trigram count to consider keeping")
    # Keeps the models near 60 MB.
    ap.add_argument("--prune", type=float, default=7e-9,
                    help="entropy pruning threshold per model byte (higher "
                         "is smaller)")
    # Wikipedia alone would be ~3x the chat text; this ratio keeps chat about
    # a third of the corpus, which is what chat-style typing accuracy needs.
    ap.add_argument("--lccc-dialogs", type=int, default=6_820_506,
                    help="LCCC dialogues to use (default: all of train)")
    ap.add_argument("--wiki-limit", type=int, default=800_000,
                    help="max Wikipedia articles (0 = all)")
    args = ap.parse_args()

    out = os.path.abspath(args.out_dir)
    hans, hant = os.path.join(out, "hans"), os.path.join(out, "hant")

    prepare(hans, args.wiki_limit, args.lccc_dialogs)
    build_lexicon(os.path.join(HERE, "rawdict.txt"),
                  os.path.join(hans, "counts.tsv"),
                  os.path.join(hans, "lexicon.tsv"), min_count=10)
    convert_traditional(hans, hant)

    lmbuild = os.path.join(out, "lmbuild")
    subprocess.run([os.environ.get("CXX", "c++"), "-O2", "-std=c++17",
                    "-o", lmbuild, os.path.join(HERE, "lmbuild.cpp")],
                   check=True)
    for script, d in (("hans", hans), ("hant", hant)):
        subprocess.run([lmbuild, os.path.join(d, "lexicon.tsv"),
                        os.path.join(d, "seg.txt"),
                        os.path.join(out, f"zh_{script}.dat"),
                        "--t2", str(args.cutoff), "--t3", str(args.cutoff),
                        "--prune", str(args.prune)],
                       check=True)


if __name__ == "__main__":
    main()
