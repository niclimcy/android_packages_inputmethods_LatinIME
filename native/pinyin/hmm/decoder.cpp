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

#include "decoder.h"

#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cstring>
#include <map>

namespace pinyin_hmm {

namespace {

constexpr int kMaxSyllableLetters = 6;
constexpr size_t kBeam = 24;
constexpr size_t kMaxEdgesPerSpan = 48;
constexpr size_t kMaxWalkNodes = 30000;
constexpr int kMaxAbbreviated = 6;
// log10 penalties. They must outweigh the language-model gain from guessing,
// otherwise "bj" would beat an exactly typed word.
constexpr float kAbbreviationCost = -2.0f;
constexpr float kPartialSyllableCost = -0.8f;
constexpr size_t kMaxCandidates = 30;
constexpr size_t kMaxContextChars = 12;

bool IsHan(char16_t c) { return (c >= 0x4E00 && c <= 0x9FFF) || (c >= 0x3400 && c <= 0x4DBF); }

}  // namespace

Decoder::Decoder() {}

Decoder::~Decoder() { Close(); }

const uint32_t* Decoder::U32(int sec) const {
    return reinterpret_cast<const uint32_t*>(mBase + mHeader->section_offset[sec]);
}
const uint16_t* Decoder::U16(int sec) const {
    return reinterpret_cast<const uint16_t*>(mBase + mHeader->section_offset[sec]);
}
const int16_t* Decoder::I16(int sec) const {
    return reinterpret_cast<const int16_t*>(mBase + mHeader->section_offset[sec]);
}

bool Decoder::Open(const char* path) {
    Close();
    int fd = open(path, O_RDONLY);
    if (fd < 0) return false;
    struct stat st;
    if (fstat(fd, &st) != 0 || st.st_size < (off_t)sizeof(Header)) {
        close(fd);
        return false;
    }
    void* m = mmap(nullptr, st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (m == MAP_FAILED) return false;
    const Header* h = static_cast<const Header*>(m);
    if (h->magic != kMagic || h->version != kVersion) {
        munmap(m, st.st_size);
        return false;
    }
    mMap = m;
    mMapLen = st.st_size;
    mBase = static_cast<const uint8_t*>(m);
    mHeader = h;

    mSyllableNames.clear();
    const char* syl = reinterpret_cast<const char*>(mBase + h->section_offset[kSecSyllables]);
    for (uint32_t i = 0; i < h->num_syllables; i++)
        mSyllableNames.emplace_back(std::u16string(syl + i * kSyllableChars,
                                                   syl + (i + 1) * kSyllableChars)
                                        .c_str());

    const uint32_t* off = U32(kSecWordTextOff);
    const uint16_t* text = U16(kSecWordText);
    mMaxWordChars = 1;
    mWordIndex.resize(h->num_words - 1);
    for (uint32_t w = 1; w < h->num_words; w++) {
        mWordIndex[w - 1] = w;
        mMaxWordChars = std::max<int>(mMaxWordChars, off[w + 1] - off[w]);
    }
    std::sort(mWordIndex.begin(), mWordIndex.end(), [&](uint32_t a, uint32_t b) {
        return std::lexicographical_compare(text + off[a], text + off[a + 1], text + off[b],
                                            text + off[b + 1]);
    });
    return true;
}

void Decoder::Close() {
    if (mMap) munmap(mMap, mMapLen);
    mMap = nullptr;
    mBase = nullptr;
    mHeader = nullptr;
    mWordIndex.clear();
}

std::u16string Decoder::WordText(uint32_t w) const {
    const uint32_t* off = U32(kSecWordTextOff);
    const uint16_t* text = U16(kSecWordText);
    return std::u16string(reinterpret_cast<const char16_t*>(text + off[w]),
                          off[w + 1] - off[w]);
}

uint32_t Decoder::FindWord(const std::u16string& s) const {
    const uint32_t* off = U32(kSecWordTextOff);
    const uint16_t* text = U16(kSecWordText);
    const uint16_t* b = reinterpret_cast<const uint16_t*>(s.data());
    const uint16_t* e = b + s.size();
    auto it = std::lower_bound(mWordIndex.begin(), mWordIndex.end(), 0u,
                               [&](uint32_t w, uint32_t) {
                                   return std::lexicographical_compare(
                                       text + off[w], text + off[w + 1], b, e);
                               });
    if (it == mWordIndex.end()) return kNoWord;
    uint32_t w = *it;
    return std::equal(text + off[w], text + off[w + 1], b, e) ? w : kNoWord;
}

float Decoder::Uni(uint32_t w) const { return I16(kSecUnigram)[2 * w] / kLogScale; }

float Decoder::Bigram(uint32_t a, uint32_t b, long* idx) const {
    const uint32_t* row = U32(kSecBigramRow);
    const uint32_t* next = U32(kSecBigramNext);
    const uint32_t* lo = next + row[a];
    const uint32_t* hi = next + row[a + 1];
    const uint32_t* it = std::lower_bound(lo, hi, b);
    if (it != hi && *it == b) {
        *idx = it - next;
        return I16(kSecBigramProb)[2 * (it - next)] / kLogScale;
    }
    *idx = -1;
    return I16(kSecUnigram)[2 * a + 1] / kLogScale + Uni(b);
}

float Decoder::LogProb(uint32_t a, uint32_t b, uint32_t c) const {
    long ctx = -1;
    if (a != kNoWord) Bigram(a, b, &ctx);
    long idx;
    float lower = Bigram(b, c, &idx);
    if (ctx < 0) return lower;
    const uint32_t* row = U32(kSecTrigramRow);
    const uint32_t* next = U32(kSecTrigramNext);
    const uint32_t* lo = next + row[ctx];
    const uint32_t* hi = next + row[ctx + 1];
    const uint32_t* it = std::lower_bound(lo, hi, c);
    if (it != hi && *it == c) return I16(kSecTrigramProb)[it - next] / kLogScale;
    return I16(kSecBigramProb)[2 * ctx + 1] / kLogScale + lower;
}

void Decoder::SeedContext(const std::u16string& context, uint32_t* prev, uint32_t* cur) const {
    *prev = kNoWord;
    *cur = kBosId;
    size_t end = context.size();
    size_t start = end;
    while (start > 0 && end - start < kMaxContextChars && IsHan(context[start - 1])) start--;
    std::u16string han = context.substr(start, end - start);

    // Greedy longest-suffix segmentation; at most two words are needed.
    uint32_t found[2] = {kNoWord, kNoWord};
    size_t pos = han.size();
    for (int k = 0; k < 2 && pos > 0; k++) {
        for (size_t len = std::min<size_t>(pos, mMaxWordChars); len > 0; len--) {
            uint32_t w = FindWord(han.substr(pos - len, len));
            if (w != kNoWord) {
                found[k] = w;
                pos -= len;
                break;
            }
        }
        if (found[k] == kNoWord) break;
    }
    if (found[0] == kNoWord) return;
    *cur = found[0];
    *prev = found[1] != kNoWord ? found[1] : kBosId;
}

void Decoder::Walk(const char* s, int n, int start, int pos, uint32_t node, float cost,
                   int abbr) {
    static size_t visited;
    if (pos == start) visited = 0;
    if (++visited > kMaxWalkNodes) return;

    const uint32_t* node_edge = U32(kSecTrieNodeEdge);
    const uint32_t* node_word = U32(kSecTrieNodeWord);
    const uint16_t* edge_syl = U16(kSecTrieEdgeSyl);
    const uint32_t* edge_child = U32(kSecTrieEdgeChild);
    const uint32_t* words = U32(kSecTrieWords);

    if (pos > start) {
        for (uint32_t i = node_word[node]; i < node_word[node + 1]; i++)
            mEdges[start].push_back({pos, words[i], cost});
    }
    if (pos >= n) return;

    const uint32_t e_lo = node_edge[node], e_hi = node_edge[node + 1];
    for (int len = 1; len <= kMaxSyllableLetters && pos + len <= n; len++) {
        std::u16string sub(s + pos, s + pos + len);
        bool at_end = pos + len == n;

        // Exact syllable.
        auto sit = std::lower_bound(mSyllableNames.begin(), mSyllableNames.end(), sub);
        if (sit != mSyllableNames.end() && *sit == sub) {
            uint16_t sid = sit - mSyllableNames.begin();
            const uint16_t* it = std::lower_bound(edge_syl + e_lo, edge_syl + e_hi, sid);
            if (it != edge_syl + e_hi && *it == sid)
                Walk(s, n, start, pos + len, edge_child[it - edge_syl], cost, abbr);
        }

        // Initial-only abbreviation (jianpin), or an unfinished final syllable.
        bool abbreviation = len == 1 && abbr < kMaxAbbreviated;
        bool partial = at_end && len >= 2;
        if (!abbreviation && !partial) continue;
        for (uint32_t e = e_lo; e < e_hi; e++) {
            const std::u16string& name = mSyllableNames[edge_syl[e]];
            if (name.size() <= (size_t)len || name.compare(0, len, sub) != 0) continue;
            Walk(s, n, start, pos + len, edge_child[e],
                 cost + (len == 1 ? kAbbreviationCost : kPartialSyllableCost),
                 abbr + (len == 1 ? 1 : 0));
        }
    }
}

void Decoder::BuildEdges(const char* s, int n) {
    mEdges.assign(n + 1, {});
    for (int start = 0; start < n; start++) {
        Walk(s, n, start, start, 0, 0.0f, 0);
        // Keep only the best few words per span.
        auto& edges = mEdges[start];
        std::sort(edges.begin(), edges.end(), [&](const Edge& a, const Edge& b) {
            if (a.end != b.end) return a.end < b.end;
            return a.cost + Uni(a.word) > b.cost + Uni(b.word);
        });
        std::vector<Edge> kept;
        size_t run = 0;
        for (size_t i = 0; i < edges.size(); i++) {
            run = (i > 0 && edges[i].end == edges[i - 1].end) ? run + 1 : 0;
            if (run < kMaxEdgesPerSpan &&
                (run == 0 || edges[i].word != edges[i - 1].word))
                kept.push_back(edges[i]);
        }
        edges.swap(kept);
    }
}

std::u16string Decoder::PathText(int pos, int hyp) const {
    std::vector<uint32_t> words;
    while (pos >= 0 && hyp >= 0) {
        const Hyp& h = mHyps[pos][hyp];
        if (h.from_hyp < 0) break;
        words.push_back(h.cur);
        pos = h.from_pos;
        hyp = h.from_hyp;
    }
    std::u16string out;
    for (auto it = words.rbegin(); it != words.rend(); ++it) out += WordText(*it);
    return out;
}

const std::vector<Candidate>& Decoder::Decode(const char* pinyin, size_t len,
                                              const std::u16string& context) {
    mResult.clear();
    if (!IsOpen() || len == 0) return mResult;
    const int n = len;

    uint32_t ctx_prev, ctx_cur;
    SeedContext(context, &ctx_prev, &ctx_cur);

    BuildEdges(pinyin, n);

    mHyps.assign(n + 1, {});
    mHyps[0].push_back({0.0f, ctx_prev, ctx_cur, -1, -1});
    for (int pos = 0; pos <= n; pos++) {
        auto& hyps = mHyps[pos];
        // Merge equal LM states, then beam-prune. Back pointers only ever target
        // finalized positions, so reordering here is safe.
        std::sort(hyps.begin(), hyps.end(), [](const Hyp& a, const Hyp& b) {
            if (a.prev != b.prev) return a.prev < b.prev;
            if (a.cur != b.cur) return a.cur < b.cur;
            return a.score > b.score;
        });
        hyps.erase(std::unique(hyps.begin(), hyps.end(),
                               [](const Hyp& a, const Hyp& b) {
                                   return a.prev == b.prev && a.cur == b.cur;
                               }),
                   hyps.end());
        std::sort(hyps.begin(), hyps.end(),
                  [](const Hyp& a, const Hyp& b) { return a.score > b.score; });
        if (hyps.size() > kBeam) hyps.resize(kBeam);
        if (pos == n) break;

        for (size_t i = 0; i < hyps.size(); i++) {
            const Hyp h = hyps[i];
            for (const Edge& e : mEdges[pos]) {
                float score = h.score + LogProb(h.prev, h.cur, e.word) + e.cost;
                mHyps[e.end].push_back({score, h.cur, e.word, pos, (int)i});
            }
        }
    }

    auto add = [&](std::u16string text, int consumed) {
        if (text.empty() || mResult.size() >= kMaxCandidates) return;
        for (const Candidate& c : mResult)
            if (c.text == text) return;
        mResult.push_back({std::move(text), consumed});
    };

    for (size_t i = 0; i < mHyps[n].size() && i < 3; i++) add(PathText(n, i), n);

    for (int end = n; end >= 1; end--) {
        if (end < n && !mHyps[end].empty()) add(PathText(end, 0), end);

        std::vector<std::pair<float, uint32_t>> scored;
        for (const Edge& e : mEdges[0])
            if (e.end == end)
                scored.push_back({LogProb(ctx_prev, ctx_cur, e.word) + e.cost, e.word});
        std::sort(scored.begin(), scored.end(),
                  [](const auto& a, const auto& b) { return a.first > b.first; });
        size_t limit = end == n ? 8 : 3;
        for (size_t i = 0; i < scored.size() && i < limit; i++)
            add(WordText(scored[i].second), end);
    }
    return mResult;
}

}  // namespace pinyin_hmm
