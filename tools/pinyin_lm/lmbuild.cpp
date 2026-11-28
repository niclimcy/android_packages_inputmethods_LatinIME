// Copyright (C) 2026 The LineageOS Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

// Trains the word trigram model (interpolated modified Kneser-Ney, pruned by
// count and relative entropy) and packs it together with the pronunciation trie
// into the format read by native/pinyin/hmm.
//
//   lmbuild lexicon.tsv seg.txt out.dat [--t2 N] [--t3 N] [--prune X]
//
// --t2/--t3 are the minimum counts for a bigram/trigram to be considered;
// --prune then drops those that matter least for their size, which at the same
// model size decodes better than raising the count cutoffs.

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iostream>
#include <map>
#include <sstream>
#include <string>
#include <unordered_map>
#include <vector>

#include "../../native/pinyin/hmm/model_format.h"

using namespace pinyin_hmm;

namespace {

constexpr int kIdBits = 21;
// File bytes per entry: a bigram has its next id, probability and backoff, and
// the start of its trigram row; a trigram has its next id and probability.
constexpr double kBigramBytes = 12, kTrigramBytes = 6;
constexpr uint64_t kIdMask = (1ull << kIdBits) - 1;

uint64_t Key2(uint32_t a, uint32_t b) { return (uint64_t(a) << kIdBits) | b; }
uint64_t Key3(uint32_t a, uint32_t b, uint32_t c) {
    return (uint64_t(a) << (2 * kIdBits)) | (uint64_t(b) << kIdBits) | c;
}

struct Counted {
    uint64_t key;
    uint32_t count;
};

// Sorts keys and collapses duplicates into counts.
std::vector<Counted> CountKeys(std::vector<uint64_t>* keys) {
    std::sort(keys->begin(), keys->end());
    std::vector<Counted> out;
    for (size_t i = 0; i < keys->size();) {
        size_t j = i;
        while (j < keys->size() && (*keys)[j] == (*keys)[i]) j++;
        out.push_back({(*keys)[i], uint32_t(j - i)});
        i = j;
    }
    std::vector<uint64_t>().swap(*keys);
    return out;
}

// Modified Kneser-Ney (Chen & Goodman): separate discounts for counts of 1, 2
// and 3+, estimated from the counts of counts.
struct Discount {
    double d[4] = {0, 0.5, 0.5, 0.5};
    double operator()(double c) const { return c < 1 ? 0 : d[std::min(int(c), 3)]; }
};

Discount EstimateDiscount(const std::vector<uint32_t>& counts) {
    double n[5] = {0, 0, 0, 0, 0};
    for (uint32_t c : counts)
        if (c >= 1 && c <= 4) n[c]++;
    Discount D;
    if (!n[1] || !n[2] || !n[3] || !n[4]) return D;
    double y = n[1] / (n[1] + 2 * n[2]);
    for (int k = 1; k <= 3; k++)
        D.d[k] = std::clamp(k - (k + 1) * y * n[k + 1] / n[k], 0.0, double(k));
    return D;
}

int16_t Quantize(double p) {
    double v = std::log10(p) * kLogScale;
    return int16_t(std::max(-32000.0, std::min(0.0, std::round(v))));
}

void AppendUtf16(const std::string& s, std::vector<uint16_t>* out) {
    for (size_t i = 0; i < s.size();) {
        unsigned char c = s[i];
        uint32_t cp;
        int n;
        if (c < 0x80) { cp = c; n = 1; }
        else if (c < 0xE0) { cp = c & 0x1F; n = 2; }
        else if (c < 0xF0) { cp = c & 0x0F; n = 3; }
        else { cp = c & 0x07; n = 4; }
        for (int k = 1; k < n; k++) cp = (cp << 6) | (s[i + k] & 0x3F);
        i += n;
        if (cp >= 0x10000) {
            cp -= 0x10000;
            out->push_back(0xD800 + (cp >> 10));
            out->push_back(0xDC00 + (cp & 0x3FF));
        } else {
            out->push_back(cp);
        }
    }
}

std::vector<std::string> SplitChars(const std::string& s) {
    std::vector<std::string> chars;
    for (size_t i = 0; i < s.size();) {
        unsigned char c = s[i];
        int n = c < 0x80 ? 1 : c < 0xE0 ? 2 : c < 0xF0 ? 3 : 4;
        chars.push_back(s.substr(i, n));
        i += n;
    }
    return chars;
}

struct Lexicon {
    std::vector<std::string> words;  // index = id; [0] is <s>
    std::vector<std::vector<std::vector<uint16_t>>> readings;
    std::vector<std::string> syllables;
    std::unordered_map<std::string, uint32_t> ids;
};

bool LoadLexicon(const char* path, Lexicon* lex) {
    std::ifstream in(path);
    if (!in) return false;
    std::map<std::string, uint16_t> syl_ids;
    std::vector<std::vector<std::vector<std::string>>> raw(1);
    lex->words.push_back("");
    std::string line;
    while (std::getline(in, line)) {
        size_t tab = line.find('\t');
        if (tab == std::string::npos) continue;
        std::string word = line.substr(0, tab);
        std::vector<std::vector<std::string>> readings;
        std::stringstream rs(line.substr(tab + 1));
        std::string reading;
        while (std::getline(rs, reading, '|')) {
            std::vector<std::string> syl;
            std::stringstream ss(reading);
            std::string s;
            while (ss >> s) {
                syl_ids[s] = 0;
                syl.push_back(s);
            }
            if (!syl.empty()) readings.push_back(syl);
        }
        lex->ids[word] = lex->words.size();
        lex->words.push_back(word);
        raw.push_back(readings);
    }
    uint16_t next = 0;
    for (auto& kv : syl_ids) {
        kv.second = next++;
        lex->syllables.push_back(kv.first);
    }
    lex->readings.resize(raw.size());
    for (size_t i = 0; i < raw.size(); i++) {
        for (const auto& r : raw[i]) {
            std::vector<uint16_t> ids;
            for (const auto& s : r) ids.push_back(syl_ids[s]);
            lex->readings[i].push_back(ids);
        }
    }
    return true;
}

template <typename T>
void WriteSection(std::ofstream& out, Header* h, Section sec, const std::vector<T>& v) {
    while (out.tellp() % 4) out.put(0);
    h->section_offset[sec] = uint32_t(out.tellp());
    out.write(reinterpret_cast<const char*>(v.data()), v.size() * sizeof(T));
}

}  // namespace

int main(int argc, char** argv) {
    if (argc < 4) {
        fprintf(stderr, "usage: %s lexicon.tsv seg.txt out.dat [--t2 N] [--t3 N] [--prune X]\n",
                argv[0]);
        return 1;
    }
    uint32_t t2 = 3, t3 = 3;
    double prune = 0;
    for (int i = 4; i + 1 < argc; i += 2) {
        if (!strcmp(argv[i], "--t2")) t2 = atoi(argv[i + 1]);
        else if (!strcmp(argv[i], "--t3")) t3 = atoi(argv[i + 1]);
        else if (!strcmp(argv[i], "--prune")) prune = atof(argv[i + 1]);
    }

    Lexicon lex;
    if (!LoadLexicon(argv[1], &lex)) { perror("lexicon"); return 1; }
    const uint32_t V = lex.words.size();
    if (V >= (1u << kIdBits)) { fprintf(stderr, "vocabulary too large\n"); return 1; }
    fprintf(stderr, "vocab %u, syllables %zu\n", V, lex.syllables.size());

    // Corpus -> n-gram keys. A token missing from the lexicon (a rare word that
    // was cut by the frequency threshold) falls back to its characters.
    std::vector<uint64_t> tri_keys, bi_keys;
    std::vector<uint64_t> uni_raw(V, 0);
    uint64_t tokens;
    {
        std::ifstream in(argv[2]);
        if (!in) { perror("corpus"); return 1; }
        std::string line;
        std::vector<uint32_t> sent;
        uint64_t sentences = 0;
        while (std::getline(in, line)) {
            sent.clear();
            std::stringstream ss(line);
            std::string tok;
            bool ok = true;
            while (ss >> tok) {
                auto it = lex.ids.find(tok);
                if (it != lex.ids.end()) { sent.push_back(it->second); continue; }
                std::vector<std::string> chars = SplitChars(tok);
                for (size_t i = 0; i < chars.size() && ok;) {
                    bool matched = false;
                    for (size_t len = std::min<size_t>(chars.size() - i, 8); len > 0; len--) {
                        std::string piece;
                        for (size_t k = 0; k < len; k++) piece += chars[i + k];
                        auto pit = lex.ids.find(piece);
                        if (pit != lex.ids.end()) {
                            sent.push_back(pit->second);
                            i += len;
                            matched = true;
                            break;
                        }
                    }
                    ok = matched;
                }
                if (!ok) break;
            }
            if (!ok || sent.empty()) continue;
            sentences++;
            uint32_t p2 = kBosId, p1 = kBosId;
            for (uint32_t w : sent) {
                tri_keys.push_back(Key3(p2, p1, w));
                bi_keys.push_back(Key2(p1, w));
                uni_raw[w]++;
                p2 = p1;
                p1 = w;
            }
        }
        uni_raw[kBosId] = sentences;
        tokens = tri_keys.size();
        fprintf(stderr, "%llu sentences, %llu tokens\n", (unsigned long long)sentences,
                (unsigned long long)tokens);
    }

    std::vector<Counted> tri = CountKeys(&tri_keys);
    std::vector<Counted> bi = CountKeys(&bi_keys);
    fprintf(stderr, "unique trigrams %zu, bigrams %zu\n", tri.size(), bi.size());

    // Continuation counts: distinct left contexts.
    std::vector<uint64_t> k2;
    k2.reserve(tri.size());
    for (const auto& t : tri) k2.push_back(Key2((t.key >> kIdBits) & kIdMask, t.key & kIdMask));
    std::vector<Counted> cont2 = CountKeys(&k2);
    std::vector<uint32_t> cont1(V, 0);
    for (const auto& b : bi) cont1[b.key & kIdMask]++;

    // Trigram (BOS, BOS, w) is the sentence-initial bigram, not a trigram.
    std::vector<uint32_t> raw3, raw2, c1;
    for (const auto& t : tri) if ((t.key >> kIdBits) != 0) raw3.push_back(t.count);
    for (const auto& c : cont2) raw2.push_back(c.count);
    for (uint32_t c : cont1) if (c) c1.push_back(c);
    const Discount D3 = EstimateDiscount(raw3), D2 = EstimateDiscount(raw2),
                   D1 = EstimateDiscount(c1);
    for (const auto& [name, D] : {std::pair{"D3", D3}, {"D2", D2}, {"D1", D1}})
        fprintf(stderr, "discounts %s=%.3f/%.3f/%.3f\n", name, D.d[1], D.d[2], D.d[3]);

    auto Cont2 = [&](uint64_t key) -> uint32_t {
        auto it = std::lower_bound(cont2.begin(), cont2.end(), key,
                                   [](const Counted& c, uint64_t k) { return c.key < k; });
        return (it != cont2.end() && it->key == key) ? it->count : 0;
    };

    // Unigrams.
    std::vector<double> p1(V, 0);
    {
        double total = 0, discounted = 0;
        for (uint32_t w = 1; w < V; w++) { total += cont1[w]; discounted += D1(cont1[w]); }
        double gamma = discounted / total;
        for (uint32_t w = 1; w < V; w++)
            p1[w] = (cont1[w] - D1(cont1[w])) / total + gamma / (V - 1);
    }

    // Denominators come from the unpruned data; pruned mass is returned through
    // a normalized backoff weight (as in SRILM-style pruning).
    auto Adjusted = [&](const Counted& c) -> double {
        return (c.key >> kIdBits) == kBosId ? c.count : Cont2(c.key);
    };
    std::vector<double> row_sum(V, 0), row_disc(V, 0);
    for (const auto& c : bi) {
        uint32_t x = c.key >> kIdBits;
        double a = Adjusted(c);
        row_sum[x] += a;
        row_disc[x] += D2(a);
    }

    // Trigram context totals over the full data.
    struct Ctx { uint64_t key; double sum, disc; };
    std::vector<Ctx> ctxs;
    for (const auto& t : tri) {
        if ((t.key >> (2 * kIdBits)) == 0 && ((t.key >> kIdBits) & kIdMask) == 0) continue;
        uint64_t k = t.key >> kIdBits;
        if (ctxs.empty() || ctxs.back().key != k) ctxs.push_back({k, 0, 0});
        ctxs.back().sum += t.count;
        ctxs.back().disc += D3(t.count);
    }
    auto FindCtx = [&](uint64_t k) -> const Ctx& {
        return *std::lower_bound(ctxs.begin(), ctxs.end(), k,
                                 [](const Ctx& c, uint64_t key) { return c.key < key; });
    };

    // Pruning (before estimation, so the pruned model still normalizes).
    std::vector<Counted> kept3;
    std::vector<uint64_t> need2;
    for (const auto& t : tri) {
        uint32_t a = t.key >> (2 * kIdBits);
        if (t.count >= t3 && !(a == 0 && ((t.key >> kIdBits) & kIdMask) == 0)) {
            kept3.push_back(t);
            need2.push_back(Key2(a, (t.key >> kIdBits) & kIdMask));
        }
    }
    std::sort(need2.begin(), need2.end());
    std::vector<Counted> kept2;
    for (const auto& b : bi) {
        bool keep = b.count >= t2 || std::binary_search(need2.begin(), need2.end(), b.key);
        if (keep) kept2.push_back(b);
    }

    auto BigramP = [&](const Counted& c) {
        uint32_t x = c.key >> kIdBits, y = c.key & kIdMask;
        double a = Adjusted(c);
        return (a - D2(a)) / row_sum[x] + row_disc[x] / row_sum[x] * p1[y];
    };
    auto Find = [](const std::vector<Counted>& v, uint64_t key) -> long {
        auto it = std::lower_bound(v.begin(), v.end(), key,
                                   [](const Counted& c, uint64_t k) { return c.key < k; });
        return (it != v.end() && it->key == key) ? it - v.begin() : -1;
    };

    // Entropy pruning (Stolcke 1998): beyond the count floors, drop each n-gram
    // whose removal raises the relative entropy to the floored model by less than
    // --prune per byte it takes in the model file. Each n-gram is judged against
    // the floored model, highest order first, as SRILM does.
    if (prune > 0) {
        // Relative entropy added by backing off one n-gram (p, with backoff
        // target lower) from a context of probability ph whose listed n-grams
        // leave num and den unlisted mass in this model and the lower one.
        auto Delta = [](double ph, double p, double lower, double num, double den) {
            if (num <= 0 || den <= 0) return HUGE_VAL;
            double bow = num / den, bow_new = (num + p) / (den + lower);
            return -ph * (p * (std::log(bow_new * lower) - std::log(p)) +
                          num * (std::log(bow_new) - std::log(bow)));
        };
        std::vector<double> cand_p(kept2.size()), lp(V, 0), ll(V, 0);
        for (size_t i = 0; i < kept2.size(); i++) {
            uint32_t x = kept2[i].key >> kIdBits, y = kept2[i].key & kIdMask;
            cand_p[i] = BigramP(kept2[i]);
            lp[x] += cand_p[i];
            ll[x] += p1[y];
        }
        auto CandP2 = [&](uint32_t x, uint32_t y) {
            long i = Find(kept2, Key2(x, y));
            return i >= 0 ? cand_p[i] : std::max(1e-6, (1 - lp[x]) / (1 - ll[x])) * p1[y];
        };

        std::vector<Counted> pruned3;
        std::vector<double> p, lower;
        for (size_t i = 0; i < kept3.size();) {
            uint64_t ctx_key = kept3[i].key >> kIdBits;
            size_t j = i;
            while (j < kept3.size() && kept3[j].key >> kIdBits == ctx_key) j++;
            const Ctx& ctx = FindCtx(ctx_key);
            p.clear();
            lower.clear();
            double num = 1, den = 1;
            for (size_t k = i; k < j; k++) {
                const uint32_t b = ctx_key & kIdMask, c = kept3[k].key & kIdMask;
                lower.push_back(CandP2(b, c));
                p.push_back((kept3[k].count - D3(kept3[k].count)) / ctx.sum +
                            ctx.disc / ctx.sum * lower.back());
                num -= p.back();
                den -= lower.back();
            }
            for (size_t k = i; k < j; k++)
                if (Delta(ctx.sum / tokens, p[k - i], lower[k - i], num, den) >=
                    prune * kTrigramBytes)
                    pruned3.push_back(kept3[k]);
            i = j;
        }
        kept3.swap(pruned3);

        need2.clear();
        for (const auto& t : kept3) need2.push_back(t.key >> kIdBits);
        std::sort(need2.begin(), need2.end());
        std::vector<Counted> pruned2;
        for (size_t i = 0; i < kept2.size(); i++) {
            uint32_t x = kept2[i].key >> kIdBits, y = kept2[i].key & kIdMask;
            if (std::binary_search(need2.begin(), need2.end(), kept2[i].key) ||
                Delta(double(uni_raw[x]) / tokens, cand_p[i], p1[y], 1 - lp[x], 1 - ll[x]) >=
                    prune * kBigramBytes)
                pruned2.push_back(kept2[i]);
        }
        kept2.swap(pruned2);
    }
    fprintf(stderr, "kept bigrams %zu, trigrams %zu\n", kept2.size(), kept3.size());

    const size_t NB = kept2.size();
    std::vector<int16_t> bi_logp(NB), bi_bow(NB, 0);
    std::vector<uint32_t> bi_row(V + 1, 0), bi_next(NB);
    std::vector<double> listed_p(V, 0), listed_lower(V, 0);
    for (size_t i = 0; i < NB; i++) {
        uint32_t x = kept2[i].key >> kIdBits, y = kept2[i].key & kIdMask;
        double p = BigramP(kept2[i]);
        bi_logp[i] = Quantize(p);
        bi_next[i] = y;
        bi_row[x + 1]++;
        listed_p[x] += p;
        listed_lower[x] += p1[y];
    }
    for (uint32_t x = 0; x < V; x++) bi_row[x + 1] += bi_row[x];
    std::vector<double> bow2(V, 1.0);
    for (uint32_t x = 0; x < V; x++)
        if (row_sum[x] && listed_lower[x] < 1)
            bow2[x] = std::max(1e-6, (1 - listed_p[x]) / (1 - listed_lower[x]));

    // P(y | x) under the pruned bigram model, the backoff target for trigrams.
    auto P2 = [&](uint32_t x, uint32_t y) {
        long i = Find(kept2, Key2(x, y));
        if (i >= 0) return std::pow(10.0, bi_logp[i] / kLogScale);
        return bow2[x] * p1[y];
    };

    const size_t NT = kept3.size();
    std::vector<int16_t> tri_logp(NT);
    std::vector<uint32_t> tri_next(NT), tri_row(NB + 1, 0);
    std::vector<double> t_listed(NB, 0), t_lower(NB, 0);
    for (size_t i = 0; i < NT; i++) {
        uint32_t a = kept3[i].key >> (2 * kIdBits), b = (kept3[i].key >> kIdBits) & kIdMask,
                 c = kept3[i].key & kIdMask;
        long j = Find(kept2, Key2(a, b));
        if (j < 0) { fprintf(stderr, "missing context bigram\n"); return 1; }
        const Ctx& ctx = FindCtx(Key2(a, b));
        double lower = P2(b, c);
        double p = (kept3[i].count - D3(kept3[i].count)) / ctx.sum + ctx.disc / ctx.sum * lower;
        tri_logp[i] = Quantize(p);
        tri_next[i] = c;
        tri_row[j + 1]++;
        t_listed[j] += p;
        t_lower[j] += lower;
    }
    for (size_t j = 0; j < NB; j++) {
        tri_row[j + 1] += tri_row[j];
        if (t_listed[j] > 0 && t_lower[j] < 1)
            bi_bow[j] = Quantize(std::max(1e-6, (1 - t_listed[j]) / (1 - t_lower[j])));
    }

    // Unigram table.
    std::vector<int16_t> uni(2 * V);
    for (uint32_t w = 0; w < V; w++) {
        uni[2 * w] = w == kBosId ? int16_t(-32000) : Quantize(p1[w]);
        uni[2 * w + 1] = Quantize(bow2[w]);
    }

    // Pronunciation trie.
    struct Node { std::map<uint16_t, uint32_t> kids; std::vector<uint32_t> words; };
    std::vector<Node> nodes(1);
    uint32_t max_syl = 0;
    for (uint32_t w = 1; w < V; w++) {
        for (const auto& r : lex.readings[w]) {
            uint32_t n = 0;
            for (uint16_t s : r) {
                auto it = nodes[n].kids.find(s);
                if (it == nodes[n].kids.end()) {
                    nodes.emplace_back();
                    it = nodes[n].kids.emplace(s, nodes.size() - 1).first;
                }
                n = it->second;
            }
            nodes[n].words.push_back(w);
            max_syl = std::max<uint32_t>(max_syl, r.size());
        }
    }
    std::vector<uint32_t> node_edge{0}, node_word{0}, edge_child, trie_words;
    std::vector<uint16_t> edge_syl;
    for (auto& n : nodes) {
        for (const auto& kv : n.kids) { edge_syl.push_back(kv.first); edge_child.push_back(kv.second); }
        std::sort(n.words.begin(), n.words.end());
        n.words.erase(std::unique(n.words.begin(), n.words.end()), n.words.end());
        trie_words.insert(trie_words.end(), n.words.begin(), n.words.end());
        node_edge.push_back(edge_syl.size());
        node_word.push_back(trie_words.size());
    }

    // Strings.
    std::vector<char> syl_table(lex.syllables.size() * kSyllableChars, 0);
    for (size_t i = 0; i < lex.syllables.size(); i++)
        memcpy(&syl_table[i * kSyllableChars], lex.syllables[i].data(),
               std::min<size_t>(lex.syllables[i].size(), kSyllableChars - 1));
    std::vector<uint32_t> text_off{0};
    std::vector<uint16_t> text;
    for (uint32_t w = 0; w < V; w++) {
        AppendUtf16(lex.words[w], &text);
        text_off.push_back(text.size());
    }

    Header h;
    memset(&h, 0, sizeof(h));
    h.magic = kMagic;
    h.version = kVersion;
    h.num_syllables = lex.syllables.size();
    h.num_words = V;
    h.num_nodes = nodes.size();
    h.num_edges = edge_syl.size();
    h.num_bigrams = NB;
    h.num_trigrams = NT;
    h.max_word_syllables = max_syl;

    std::vector<int16_t> bi_prob(2 * NB);
    for (size_t i = 0; i < NB; i++) { bi_prob[2 * i] = bi_logp[i]; bi_prob[2 * i + 1] = bi_bow[i]; }

    std::ofstream out(argv[3], std::ios::binary);
    out.write(reinterpret_cast<const char*>(&h), sizeof(h));
    WriteSection(out, &h, kSecSyllables, syl_table);
    WriteSection(out, &h, kSecWordTextOff, text_off);
    WriteSection(out, &h, kSecWordText, text);
    WriteSection(out, &h, kSecUnigram, uni);
    WriteSection(out, &h, kSecTrieNodeEdge, node_edge);
    WriteSection(out, &h, kSecTrieNodeWord, node_word);
    WriteSection(out, &h, kSecTrieEdgeSyl, edge_syl);
    WriteSection(out, &h, kSecTrieEdgeChild, edge_child);
    WriteSection(out, &h, kSecTrieWords, trie_words);
    WriteSection(out, &h, kSecBigramRow, bi_row);
    WriteSection(out, &h, kSecBigramNext, bi_next);
    WriteSection(out, &h, kSecBigramProb, bi_prob);
    WriteSection(out, &h, kSecTrigramRow, tri_row);
    WriteSection(out, &h, kSecTrigramNext, tri_next);
    WriteSection(out, &h, kSecTrigramProb, tri_logp);
    out.seekp(0);
    out.write(reinterpret_cast<const char*>(&h), sizeof(h));
    out.close();
    fprintf(stderr, "trie nodes %zu, edges %zu\n", nodes.size(), edge_syl.size());
    return 0;
}
