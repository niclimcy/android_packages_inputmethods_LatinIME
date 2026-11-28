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

import android.content.Context;
import android.util.Log;

import java.io.File;

/**
 * Owns the language-model lifecycle for the native decoder
 * ({@link PinyinDecoderService}). The model is a separate data file, not
 * bundled in the APK, so it can be installed and updated independently.
 */
public class PinyinDecoder {
    private static final String TAG = "PinyinDecoder";
    private static final String MODEL_DIR = "pinyin";
    private static final String MODEL_FILE = "zh_hans.dat";

    private boolean mInited;

    /** Where the model is expected. */
    public static File getModelFile(final Context context) {
        return new File(new File(context.getFilesDir(), MODEL_DIR), MODEL_FILE);
    }

    /** Opens the installed model. Idempotent; false if no model is installed. */
    public boolean open(final Context context) {
        if (mInited) {
            return true;
        }
        final File model = getModelFile(context);
        if (!model.isFile()) {
            Log.w(TAG, "No Pinyin model at " + model);
            return false;
        }
        try {
            mInited = PinyinDecoderService.nativeOpen(model.getAbsolutePath());
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "Pinyin native library not available", e);
        }
        if (!mInited) {
            Log.e(TAG, "Failed to open Pinyin model " + model);
        }
        return mInited;
    }

    public void close() {
        if (mInited) {
            PinyinDecoderService.nativeClose();
            mInited = false;
        }
    }

    public boolean isInited() {
        return mInited;
    }

    public int search(final byte[] pinyin, final int len, final String context) {
        return PinyinDecoderService.nativeSearch(pinyin, len, context);
    }

    public String getCandidate(final int index) {
        return PinyinDecoderService.nativeGetCandidate(index);
    }

    public int getConsumed(final int index) {
        return PinyinDecoderService.nativeGetConsumed(index);
    }
}
