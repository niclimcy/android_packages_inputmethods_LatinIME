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

#ifndef PINYIN_HMM_DECODER_H_
#define PINYIN_HMM_DECODER_H_

#include <stddef.h>
#include <stdint.h>

#include <string>
#include <vector>

#include "model_format.h"

namespace pinyin_hmm {

struct Candidate {
    std::u16string text;
    int consumed;  // pinyin letters covered; < input length for a prefix candidate
};

// Word-trigram Viterbi decoder over a pinyin syllable lattice.
// Not thread-safe.
class Decoder {
public:
    Decoder();
    ~Decoder();

    bool Open(const char* path);
    void Close();
    bool IsOpen() const { return mBase != nullptr; }

    // `context` is the text before the cursor; its last words seed the LM history.
    const std::vector<Candidate>& Decode(const char* pinyin, size_t len,
                                         const std::u16string& context);

private:
    struct Edge {
        int end;
        uint32_t word;
        float cost;  // log10 penalty for abbreviated / partial syllables
    };
    struct Hyp {
        float score;
        uint32_t prev, cur;
        int from_pos;
        int from_hyp;  // index into hyps of from_pos, -1 at the start
    };

    const uint32_t* U32(int sec) const;
    const uint16_t* U16(int sec) const;
    const int16_t* I16(int sec) const;
    std::u16string WordText(uint32_t w) const;
    uint32_t FindWord(const std::u16string& text) const;

    float Uni(uint32_t w) const;
    float Bigram(uint32_t a, uint32_t b, long* idx) const;
    float LogProb(uint32_t a, uint32_t b, uint32_t c) const;

    void BuildEdges(const char* s, int n);
    void Walk(const char* s, int n, int start, int pos, uint32_t node, float cost,
              int abbr);
    void SeedContext(const std::u16string& context, uint32_t* prev, uint32_t* cur) const;
    std::u16string PathText(int pos, int hyp) const;

    void* mMap = nullptr;
    size_t mMapLen = 0;
    const uint8_t* mBase = nullptr;
    const Header* mHeader = nullptr;
    std::vector<std::u16string> mSyllableNames;
    std::vector<uint32_t> mWordIndex;  // word ids sorted by text, for FindWord
    int mMaxWordChars = 1;

    std::vector<std::vector<Edge>> mEdges;  // by start position
    std::vector<std::vector<Hyp>> mHyps;    // by end position
    std::vector<Candidate> mResult;
};

}  // namespace pinyin_hmm

#endif  // PINYIN_HMM_DECODER_H_
