# Pinyin language model tools

Builds the Pinyin language models (`zh_hans.dat`, `zh_hant.dat`) that the
decoder in `native/pinyin` reads. The corpora (Chinese Wikipedia and LCCC chat)
are downloaded from Hugging Face during the build.

## Build

Run from the repository root. Needs Python 3.12+ and a C++17 compiler.

```
python -m venv tools/pinyin_lm/.venv
source tools/pinyin_lm/.venv/bin/activate
pip install -r "tools/pinyin_lm/requirements.txt"
python tools/pinyin_lm/build_model.py build/hmm
```

Options: `--cutoff`, `--prune`, `--lccc-dialogs`, `--wiki-limit` (see `--help`).

## Compare models

`evaluate.py` scores models on pinyin-to-text conversion. Each test line is the
second part of a clause, with the first part as context. Build one test set
per kind of text (web from FineWeb-2, chat from LCCC's test split) and compare
models on each; they disagree on which model is better. Do not train on
FineWeb-2, or its scores stop being comparable.

```
python tools/pinyin_lm/evaluate.py make build/web.tsv
python tools/pinyin_lm/evaluate.py make build/chat.tsv --source lccc
python tools/pinyin_lm/evaluate.py run build/chat.tsv old/zh_hans.dat build/hmm/zh_hans.dat
python tools/pinyin_lm/evaluate.py run build/chat.tsv build/hmm/zh_hans.dat --context
python tools/pinyin_lm/evaluate.py run build/web.tsv build/hmm/zh_hant.dat --script hant
```

`--context` gives the decoder the text typed before the line, as the keyboard
does; leave it off for a user starting a sentence. Reference pinyin comes from
pypinyin and some reference text has typos or equally valid alternatives, so
absolute scores stay well below 100%; only compare models with each other on
the same test set.
