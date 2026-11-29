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
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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

    public static final String SCRIPT_SIMPLIFIED = "hans";
    public static final String SCRIPT_TRADITIONAL = "hant";

    private enum Result { INSTALLED, UP_TO_DATE, FAILED }

    public interface Listener {
        /** Called on the main thread when a download or update check changes state. */
        void onStateChanged();
    }

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    // Main thread only. Kept here rather than in a settings screen so that a
    // download outlives the screen that started it, and stays visible on the
    // screen that comes back; it also stops a second tap queueing a duplicate.
    private static final Set<String> sDownloading = new HashSet<>();
    private static final Set<String> sFailed = new HashSet<>();
    private static final Set<String> sOutdated = new HashSet<>();
    private static final Set<Listener> sListeners = new HashSet<>();
    // Read by the download thread to stop a download whose language was removed.
    private static final Set<String> sCancelled = ConcurrentHashMap.newKeySet();

    private PinyinModelManager() {
    }

    /** The script of a Chinese subtype locale, or null if it is not Chinese. */
    public static String getScript(final Locale locale) {
        if (locale == null || !"zh".equals(locale.getLanguage())) {
            return null;
        }
        if ("Hant".equals(locale.getScript())) {
            return SCRIPT_TRADITIONAL;
        }
        switch (locale.getCountry()) {
            case "TW":
            case "HK":
            case "MO":
                return SCRIPT_TRADITIONAL;
            default:
                return SCRIPT_SIMPLIFIED;
        }
    }

    public static boolean isDownloading(final String script) {
        return sDownloading.contains(script);
    }

    /** True if the last download of {@code script} in this process failed. */
    public static boolean hasFailed(final String script) {
        return sFailed.contains(script);
    }

    /** True if the last update check found a newer model for {@code script}. */
    public static boolean isOutdated(final String script) {
        return sOutdated.contains(script);
    }

    /** Main thread only. */
    public static void addListener(final Listener listener) {
        sListeners.add(listener);
    }

    /** Main thread only. */
    public static void removeListener(final Listener listener) {
        sListeners.remove(listener);
    }

    private static void notifyListeners() {
        for (final Listener listener : new ArrayList<>(sListeners)) {
            listener.onStateChanged();
        }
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

    /**
     * Checks the manifest and downloads the model for {@code script} if it is
     * newer. Must be called on the main thread; ignored while that script is
     * already downloading.
     */
    public static void installOrUpdate(final Context context, final String script) {
        if (!sDownloading.add(script)) {
            return;
        }
        sFailed.remove(script);
        notifyListeners();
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
            MAIN.post(() -> {
                sDownloading.remove(script);
                if (sCancelled.contains(script)) {
                    // delete() has reset this script's state.
                } else if (finalResult == Result.FAILED) {
                    sFailed.add(script);
                } else {
                    sOutdated.remove(script);
                }
                notifyListeners();
            });
        });
    }

    /**
     * Deletes the model for {@code script}, cancelling a download of it.
     * Must be called on the main thread.
     */
    public static void delete(final Context context, final String script) {
        if (sDownloading.contains(script)) {
            sCancelled.add(script);
        }
        sFailed.remove(script);
        sOutdated.remove(script);
        final Context app = context.getApplicationContext();
        // Queued behind any running download of the script, so it deletes the
        // finished file rather than racing the download.
        EXECUTOR.execute(() -> {
            getModelFile(app, script).delete();
            PreferenceManager.getDefaultSharedPreferences(app).edit()
                    .remove(VERSION_PREF_PREFIX + getModelName(script)).apply();
            MAIN.post(() -> {
                sCancelled.remove(script);
                notifyListeners();
            });
        });
        notifyListeners();
    }

    /**
     * Reads the manifest to find which of the installed {@code scripts} have
     * a newer model (see {@link #isOutdated}). Finds none on failure.
     */
    public static void checkForUpdates(final Context context, final Collection<String> scripts) {
        final Context app = context.getApplicationContext();
        final ArrayList<String> toCheck = new ArrayList<>(scripts);
        EXECUTOR.execute(() -> {
            final Set<String> outdated = new HashSet<>();
            try {
                final JSONObject models = fetchModels(app);
                for (final String script : toCheck) {
                    final String name = getModelName(script);
                    if (isInstalled(app, script) && models.has(name) && getInstalledVersion(app,
                            name) < models.getJSONObject(name).getInt("version")) {
                        outdated.add(script);
                    }
                }
            } catch (IOException | org.json.JSONException e) {
                Log.w(TAG, "Pinyin model update check failed", e);
            }
            MAIN.post(() -> {
                sOutdated.removeAll(toCheck);
                sOutdated.addAll(outdated);
                notifyListeners();
            });
        });
    }

    private static JSONObject fetchModels(final Context context)
            throws IOException, org.json.JSONException {
        final String base = context.getString(R.string.config_pinyin_model_base_url);
        return new JSONObject(new String(readAll(base + MANIFEST),
                java.nio.charset.StandardCharsets.UTF_8)).getJSONObject("models");
    }

    private static int getInstalledVersion(final Context context, final String name) {
        return PreferenceManager.getDefaultSharedPreferences(context)
                .getInt(VERSION_PREF_PREFIX + name, 0);
    }

    private static Result install(final Context context, final String script)
            throws IOException, org.json.JSONException, java.security.GeneralSecurityException {
        final String base = context.getString(R.string.config_pinyin_model_base_url);
        final String name = getModelName(script);

        final JSONObject entry = fetchModels(context).getJSONObject(name);
        final int version = entry.getInt("version");
        final long size = entry.getLong("size");
        final String sha256 = entry.getString("sha256");

        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        final File target = getModelFile(context, script);
        if (target.isFile() && getInstalledVersion(context, name) >= version) {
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
                    if (sCancelled.contains(script)) {
                        throw new IOException("Download of " + name + " cancelled");
                    }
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
