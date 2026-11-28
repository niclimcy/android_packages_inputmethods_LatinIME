/*
 * Copyright (C) 2026 The LineageOS Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.inputmethod.pinyin;

import java.util.ArrayList;
import java.util.List;

/**
 * Holds the raw pinyin being typed and the Chinese candidates decoded from it.
 * The raw pinyin is the source of truth; every keystroke re-decodes the whole
 * string. Picking a candidate that covers only a prefix commits it and keeps
 * the rest composing, with the committed text as language-model context.
 */
public class PinyinComposer {
    private static final int PY_STRING_MAX = 27;
    private static final int MAX_CANDIDATES = 18;

    /** A decoded candidate and how many pinyin letters it consumes. */
    public static final class Candidate {
        public final String text;
        public final int consumed;

        Candidate(final String text, final int consumed) {
            this.text = text;
            this.consumed = consumed;
        }
    }

    private final PinyinDecoder mDecoder;
    private final StringBuilder mSurface = new StringBuilder();
    private final byte[] mPyBuf = new byte[PY_STRING_MAX];
    private final List<Candidate> mCandidates = new ArrayList<>();
    private String mContext = "";

    public PinyinComposer(final PinyinDecoder decoder) {
        mDecoder = decoder;
    }

    public void reset() {
        mSurface.setLength(0);
        mCandidates.clear();
    }

    public boolean isEmpty() {
        return mSurface.length() == 0;
    }

    public List<Candidate> getCandidates() {
        return mCandidates;
    }

    public String getComposingText() {
        return mSurface.toString();
    }

    // Candidate 0, or the raw pinyin if there are no candidates.
    public String getBestCandidate() {
        return mCandidates.isEmpty() ? mSurface.toString() : mCandidates.get(0).text;
    }

    /** Text before the composition; the decoder uses its last words as history. */
    public void setContext(final String context) {
        mContext = context;
    }

    public void addLetter(final char ch) {
        if (mSurface.length() >= PY_STRING_MAX) {
            return;
        }
        mSurface.append(ch);
        research();
    }

    public void deleteLast() {
        if (mSurface.length() == 0) {
            return;
        }
        mSurface.deleteCharAt(mSurface.length() - 1);
        research();
    }

    /**
     * Consumes the pinyin covered by the candidate with this text and returns
     * the number of letters left composing (0 when it covered everything).
     */
    public int pick(final String text) {
        int consumed = mSurface.length();
        for (final Candidate c : mCandidates) {
            if (c.text.equals(text)) {
                consumed = c.consumed;
                break;
            }
        }
        mSurface.delete(0, consumed);
        mContext = mContext + text;
        research();
        return mSurface.length();
    }

    private void research() {
        mCandidates.clear();
        final int len = mSurface.length();
        if (!mDecoder.isInited() || len == 0) {
            return;
        }
        for (int i = 0; i < len; i++) {
            mPyBuf[i] = (byte) mSurface.charAt(i);
        }
        final int total = mDecoder.search(mPyBuf, len, mContext);
        for (int i = 0; i < total && mCandidates.size() < MAX_CANDIDATES; i++) {
            final String s = mDecoder.getCandidate(i);
            if (s != null && !s.isEmpty()) {
                mCandidates.add(new Candidate(s, mDecoder.getConsumed(i)));
            }
        }
    }
}
