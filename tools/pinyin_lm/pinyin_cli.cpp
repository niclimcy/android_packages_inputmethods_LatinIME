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

// Host-side harness: pinyin_cli model.dat < lines   (line = "pinyin[<TAB>context]")

#include <chrono>
#include <codecvt>
#include <iostream>
#include <locale>
#include <string>

#include "../../native/pinyin/hmm/decoder.h"

int main(int argc, char** argv) {
    if (argc < 2) return 1;
    pinyin_hmm::Decoder decoder;
    if (!decoder.Open(argv[1])) {
        fprintf(stderr, "cannot open %s\n", argv[1]);
        return 1;
    }
    std::wstring_convert<std::codecvt_utf8_utf16<char16_t>, char16_t> conv;
    std::string line;
    while (std::getline(std::cin, line)) {
        std::string py = line, ctx;
        size_t tab = line.find('\t');
        if (tab != std::string::npos) { py = line.substr(0, tab); ctx = line.substr(tab + 1); }
        auto t0 = std::chrono::steady_clock::now();
        const auto& cands = decoder.Decode(py.data(), py.size(), conv.from_bytes(ctx));
        double ms = std::chrono::duration<double, std::milli>(
                        std::chrono::steady_clock::now() - t0).count();
        printf("%s  (%.1f ms)\n", line.c_str(), ms);
        for (size_t i = 0; i < cands.size() && i < 12; i++)
            printf("  %s [%d]\n", conv.to_bytes(cands[i].text).c_str(), cands[i].consumed);
    }
}
