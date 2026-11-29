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

package com.android.inputmethod.latin.settings;

import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.widget.Toast;

import androidx.annotation.RequiresApi;
import androidx.preference.CheckBoxPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;

import com.android.inputmethod.latin.R;
import com.android.inputmethod.pinyin.PinyinModelManager;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Picks the layouts of one language. While adding the language, the choice is
 * applied by Done; for an added language, each change applies at once. A
 * layout that needs downloaded data (Pinyin) asks to download it when picked,
 * and its download state, with a download, update or retry, is listed below.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
public final class LanguageLayoutsFragment extends CustomPreferenceFragment
        implements PinyinModelManager.Listener {
    static final String ARG_LANGUAGE = "language";
    static final String ARG_ADDING = "adding";
    private static final String STATE_CHECKED = "checked";

    private KeyboardLanguages mLanguages;
    private String mLanguage;
    private boolean mAdding;
    private List<KeyboardLanguages.Layout> mLayouts;
    // Layout ids.
    private final Set<String> mChecked = new LinkedHashSet<>();
    private PreferenceCategory mDataCategory;

    @Override
    public void onCreate(final Bundle icicle) {
        super.onCreate(icicle);
        final Context context = requireContext();
        mLanguages = new KeyboardLanguages(context);
        mLanguage = requireArguments().getString(ARG_LANGUAGE);
        mAdding = requireArguments().getBoolean(ARG_ADDING);
        setHasOptionsMenu(mAdding);

        mLayouts = mLanguages.getLayouts(mLanguage);
        if (icicle != null) {
            mChecked.addAll(icicle.getStringArrayList(STATE_CHECKED));
        } else if (mAdding) {
            mChecked.add(mLayouts.get(0).mId);
        } else {
            for (final KeyboardLanguages.Layout layout : mLayouts) {
                if (layout.mEnabled) {
                    mChecked.add(layout.mId);
                }
            }
        }
        final PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(context);
        setPreferenceScreen(screen);
        for (final KeyboardLanguages.Layout layout : mLayouts) {
            final CheckBoxPreference pref = new CheckBoxPreference(context);
            pref.setTitle(layout.mName);
            pref.setPersistent(false);
            pref.setChecked(mChecked.contains(layout.mId));
            pref.setOnPreferenceChangeListener((p, value) ->
                    onLayoutChanged((CheckBoxPreference) p, layout, (Boolean) value));
            screen.addPreference(pref);
        }
        mDataCategory = new PreferenceCategory(context);
        mDataCategory.setTitle(R.string.languages_data);
        screen.addPreference(mDataCategory);
    }

    @Override
    public void onResume() {
        super.onResume();
        PinyinModelManager.addListener(this);
        rebuildData();
    }

    @Override
    public void onPause() {
        PinyinModelManager.removeListener(this);
        super.onPause();
    }

    @Override
    public void onStateChanged() {
        rebuildData();
    }

    @Override
    public void onSaveInstanceState(final Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putStringArrayList(STATE_CHECKED, new ArrayList<>(mChecked));
    }

    /** Lists the added layouts whose data needs attention. */
    private void rebuildData() {
        final Context context = getContext();
        if (context == null || mAdding) {
            mDataCategory.setVisible(false);
            return;
        }
        mDataCategory.removeAll();
        final Set<String> listed = new LinkedHashSet<>();
        for (final KeyboardLanguages.Layout layout : mLayouts) {
            final String script = layout.mPinyinScript;
            if (script == null || !mChecked.contains(layout.mId) || !listed.add(script)) {
                continue;
            }
            final CharSequence status = getPinyinStatus(context, script);
            if (status == null) {
                continue;
            }
            final Preference pref = new Preference(context);
            pref.setTitle(layout.mName);
            pref.setSummary(status);
            pref.setPersistent(false);
            if (PinyinModelManager.isDownloading(script)) {
                pref.setSelectable(false);
            } else {
                pref.setOnPreferenceClickListener(p -> {
                    PinyinModelManager.installOrUpdate(context, script);
                    return true;
                });
            }
            mDataCategory.addPreference(pref);
        }
        mDataCategory.setVisible(mDataCategory.getPreferenceCount() > 0);
    }

    /** The data status of an added Pinyin layout, or null if nothing needs doing. */
    static CharSequence getPinyinStatus(final Context context, final String script) {
        if (PinyinModelManager.isDownloading(script)) {
            return context.getString(R.string.pinyin_model_downloading);
        }
        if (PinyinModelManager.hasFailed(script)) {
            return context.getString(R.string.pinyin_model_failed);
        }
        if (!PinyinModelManager.isInstalled(context, script)) {
            return context.getString(R.string.pinyin_model_missing);
        }
        if (PinyinModelManager.isOutdated(script)) {
            return context.getString(R.string.pinyin_model_update_available);
        }
        return null;
    }

    private static boolean needsDownload(final Context context,
            final KeyboardLanguages.Layout layout) {
        return layout.mPinyinScript != null
                && !PinyinModelManager.isInstalled(context, layout.mPinyinScript)
                && !PinyinModelManager.isDownloading(layout.mPinyinScript);
    }

    private boolean onLayoutChanged(final CheckBoxPreference pref,
            final KeyboardLanguages.Layout layout, final boolean checked) {
        final Context context = requireContext();
        if (!checked && mChecked.size() == 1) {
            // Removing the language is edit mode's job, not unticking its last layout.
            Toast.makeText(context, R.string.languages_keep_one_layout, Toast.LENGTH_SHORT)
                    .show();
            return false;
        }
        if (checked && !mAdding && needsDownload(context, layout)) {
            new MaterialAlertDialogBuilder(context)
                    .setTitle(getString(R.string.pinyin_model_prompt_title, layout.mFullName))
                    .setMessage(R.string.pinyin_model_prompt_message)
                    .setPositiveButton(R.string.pinyin_model_prompt_download, (d, w) -> {
                        mChecked.add(layout.mId);
                        pref.setChecked(true);
                        mLanguages.setLayouts(Collections.singletonMap(mLanguage, mChecked));
                        PinyinModelManager.installOrUpdate(context, layout.mPinyinScript);
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return false;
        }
        if (checked) {
            mChecked.add(layout.mId);
        } else {
            mChecked.remove(layout.mId);
        }
        if (!mAdding) {
            mLanguages.setLayouts(Collections.singletonMap(mLanguage, mChecked));
            rebuildData();
        }
        return true;
    }

    @Override
    public void onCreateOptionsMenu(final Menu menu, final MenuInflater inflater) {
        final MenuItem done = menu.add(R.string.languages_done)
                .setOnMenuItemClickListener(item -> {
                    onDone();
                    return true;
                });
        done.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
    }

    private void onDone() {
        final Context context = requireContext();
        final Set<String> toDownload = new LinkedHashSet<>();
        for (final KeyboardLanguages.Layout layout : mLayouts) {
            if (mChecked.contains(layout.mId) && needsDownload(context, layout)) {
                toDownload.add(layout.mPinyinScript);
            }
        }
        if (toDownload.isEmpty()) {
            add();
            return;
        }
        new MaterialAlertDialogBuilder(context)
                .setTitle(getString(R.string.pinyin_model_prompt_title,
                        mLanguages.getLanguageName(mLanguage)))
                .setMessage(R.string.pinyin_model_prompt_message)
                .setPositiveButton(R.string.pinyin_model_prompt_download, (d, w) -> {
                    for (final String script : toDownload) {
                        PinyinModelManager.installOrUpdate(context, script);
                    }
                    add();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void add() {
        mLanguages.setLayouts(Collections.singletonMap(mLanguage, mChecked));
        // Back past the language list this was picked from.
        getParentFragmentManager().popBackStack();
        getParentFragmentManager().popBackStack();
    }
}
