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

// On-disk layout shared by the decoder (reader) and tools/pinyin_lm/lmbuild.cpp
// (writer). Little-endian; every section starts 4-byte aligned.
//
// Word id 0 is the sentence-start marker <s>; real words are 1..num_words-1.
// Log probabilities are log10 scaled by kLogScale, stored as int16.

#ifndef PINYIN_HMM_MODEL_FORMAT_H_
#define PINYIN_HMM_MODEL_FORMAT_H_

#include <stdint.h>

namespace pinyin_hmm {

constexpr uint32_t kMagic = 0x31485950;  // "PYH1"
constexpr uint32_t kVersion = 1;
constexpr float kLogScale = 1000.0f;
constexpr uint32_t kBosId = 0;
constexpr uint32_t kNoWord = 0xFFFFFFFFu;
constexpr int kSyllableChars = 8;

enum Section {
    kSecSyllables,    // char[num_syllables][kSyllableChars], NUL padded
    kSecWordTextOff,  // u32[num_words + 1], offsets into kSecWordText (in UTF-16 units)
    kSecWordText,     // u16[]
    kSecUnigram,      // {i16 logp, i16 bow}[num_words]
    kSecTrieNodeEdge, // u32[num_nodes + 1], first edge of each node
    kSecTrieNodeWord, // u32[num_nodes + 1], first word of each node
    kSecTrieEdgeSyl,  // u16[num_edges], sorted within a node
    kSecTrieEdgeChild,// u32[num_edges]
    kSecTrieWords,    // u32[], word ids at a node, most frequent first
    kSecBigramRow,    // u32[num_words + 1], first bigram of each w1
    kSecBigramNext,   // u32[num_bigrams], w2, sorted within a row
    kSecBigramProb,   // {i16 logp, i16 bow}[num_bigrams]; bow is for context (w1, w2)
    kSecTrigramRow,   // u32[num_bigrams + 1], first trigram of each (w1, w2)
    kSecTrigramNext,  // u32[num_trigrams], w3, sorted within a row
    kSecTrigramProb,  // i16[num_trigrams]
    kNumSections
};

struct Header {
    uint32_t magic;
    uint32_t version;
    uint32_t num_syllables;
    uint32_t num_words;
    uint32_t num_nodes;
    uint32_t num_edges;
    uint32_t num_bigrams;
    uint32_t num_trigrams;
    uint32_t max_word_syllables;
    uint32_t reserved;
    uint32_t section_offset[kNumSections];
};

}  // namespace pinyin_hmm

#endif  // PINYIN_HMM_MODEL_FORMAT_H_
