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
 * ({@link PinyinDecoderService}). Models are installed by
 * {@link PinyinModelManager}, not bundled in the APK.
 */
public class PinyinDecoder {
    private static final String TAG = "PinyinDecoder";

    private boolean mInited;
    private String mOpenPath;
    private long mOpenModified;

    /**
     * Opens the installed model for the selected script, reopening if the
     * script changed or the file was replaced. False if no model is installed.
     */
    public boolean open(final Context context) {
        final File model = PinyinModelManager.getModelFile(context,
                PinyinModelManager.getScript(context));
        if (mInited && model.getAbsolutePath().equals(mOpenPath)
                && model.lastModified() == mOpenModified) {
            return true;
        }
        close();
        if (!model.isFile()) {
            Log.w(TAG, "No Pinyin model at " + model);
            return false;
        }
        try {
            mInited = PinyinDecoderService.nativeOpen(model.getAbsolutePath());
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "Pinyin native library not available", e);
        }
        if (mInited) {
            mOpenPath = model.getAbsolutePath();
            mOpenModified = model.lastModified();
        } else {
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
