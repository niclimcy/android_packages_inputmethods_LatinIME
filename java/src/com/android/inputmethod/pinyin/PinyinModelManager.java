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
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.preference.PreferenceManager;
import android.util.Log;

import com.android.inputmethod.latin.R;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Installs and updates the Pinyin language models, which are not part of the
 * APK. Models are published as release assets next to a {@value #MANIFEST}
 * file:
 *
 * <pre>
 * {"models": {"zh_hans.dat": {"version": 3, "size": 35772338, "sha256": "..."}}}
 * </pre>
 *
 * To ship a new model, upload it and an updated manifest to the release the
 * base URL ({@code config_pinyin_model_base_url}) points at. Devices install
 * it when the manifest version is higher than the installed one.
 */
public final class PinyinModelManager {
    private static final String TAG = "PinyinModelManager";
    private static final String MANIFEST = "pinyin_models.json";
    private static final String MODEL_DIR = "pinyin";
    private static final String VERSION_PREF_PREFIX = "pinyin_model_version_";
    private static final int TIMEOUT_MS = 20_000;

    public static final String PREF_SCRIPT = "pref_pinyin_script";
    public static final String SCRIPT_SIMPLIFIED = "hans";
    public static final String SCRIPT_TRADITIONAL = "hant";

    public enum Result { INSTALLED, UP_TO_DATE, FAILED }

    public interface Callback {
        /** Called on the main thread. */
        void onFinished(Result result);
    }

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private PinyinModelManager() {
    }

    public static String getScript(final Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context)
                .getString(PREF_SCRIPT, SCRIPT_SIMPLIFIED);
    }

    public static String getModelName(final String script) {
        return SCRIPT_TRADITIONAL.equals(script) ? "zh_hant.dat" : "zh_hans.dat";
    }

    public static File getModelFile(final Context context, final String script) {
        return new File(new File(context.getFilesDir(), MODEL_DIR), getModelName(script));
    }

    public static boolean isInstalled(final Context context, final String script) {
        return getModelFile(context, script).isFile();
    }

    /** Checks the manifest and downloads the model for {@code script} if it is newer. */
    public static void installOrUpdate(final Context context, final String script,
            final Callback callback) {
        final Context app = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            Result result;
            try {
                result = install(app, script);
            } catch (IOException | org.json.JSONException | java.security.GeneralSecurityException e) {
                Log.e(TAG, "Pinyin model install failed", e);
                result = Result.FAILED;
            }
            final Result finalResult = result;
            MAIN.post(() -> callback.onFinished(finalResult));
        });
    }

    private static Result install(final Context context, final String script)
            throws IOException, org.json.JSONException, java.security.GeneralSecurityException {
        final String base = context.getString(R.string.config_pinyin_model_base_url);
        final String name = getModelName(script);

        final JSONObject manifest = new JSONObject(
                new String(readAll(base + MANIFEST), java.nio.charset.StandardCharsets.UTF_8));
        final JSONObject entry = manifest.getJSONObject("models").getJSONObject(name);
        final int version = entry.getInt("version");
        final long size = entry.getLong("size");
        final String sha256 = entry.getString("sha256");

        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        final File target = getModelFile(context, script);
        if (target.isFile() && prefs.getInt(VERSION_PREF_PREFIX + name, 0) >= version) {
            return Result.UP_TO_DATE;
        }

        target.getParentFile().mkdirs();
        // Download beside the target so the final rename is atomic and a partial
        // file can never be loaded.
        final File temp = new File(target.getParentFile(), name + ".part");
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long total = 0;
            final HttpURLConnection conn = open(base + name);
            try (InputStream in = conn.getInputStream();
                    OutputStream out = new FileOutputStream(temp)) {
                final byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    digest.update(buf, 0, n);
                    total += n;
                }
            } finally {
                conn.disconnect();
            }
            if (total != size || !toHex(digest.digest()).equalsIgnoreCase(sha256)) {
                throw new IOException("Checksum mismatch for " + name);
            }
            if (!temp.renameTo(target)) {
                throw new IOException("Cannot move " + temp + " into place");
            }
        } finally {
            temp.delete();
        }
        prefs.edit().putInt(VERSION_PREF_PREFIX + name, version).apply();
        return Result.INSTALLED;
    }

    private static HttpURLConnection open(final String url) throws IOException {
        if (!url.startsWith("https://")) {
            throw new IOException("Refusing non-HTTPS model URL");
        }
        final HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(TIMEOUT_MS);
        conn.setReadTimeout(TIMEOUT_MS);
        if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
            final int code = conn.getResponseCode();
            conn.disconnect();
            throw new IOException("HTTP " + code + " for " + url);
        }
        return conn;
    }

    private static byte[] readAll(final String url) throws IOException {
        final HttpURLConnection conn = open(url);
        try (InputStream in = conn.getInputStream()) {
            final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            final byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            conn.disconnect();
        }
    }

    private static String toHex(final byte[] bytes) {
        final StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (final byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
