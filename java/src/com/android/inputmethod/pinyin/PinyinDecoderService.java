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

import android.util.Log;

/**
 * Native bindings for the Pinyin decoder. The JNI bridge registers these by
 * fully-qualified class name, so the class name and package must not change.
 *
 * <p>The decoder keeps process-wide state and is not reentrant: call it from
 * the IME main thread only.
 */
public class PinyinDecoderService {
    static native boolean nativeOpen(String modelPath);

    static native void nativeClose();

    /** Decodes {@code pinyin[0, len)}; returns the number of candidates. */
    static native int nativeSearch(byte[] pinyin, int len, String context);

    static native String nativeGetCandidate(int index);

    /** Pinyin letters covered by the candidate. */
    static native int nativeGetConsumed(int index);

    static {
        try {
            System.loadLibrary("jni_pinyinime");
        } catch (UnsatisfiedLinkError e) {
            Log.e("PinyinDecoderService", "Could not load jni_pinyinime", e);
        }
    }

    private PinyinDecoderService() {
    }
}
