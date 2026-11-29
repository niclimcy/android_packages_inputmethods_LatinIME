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

import androidx.annotation.RequiresApi;
import androidx.appcompat.widget.SearchView;
import androidx.preference.Preference;
import androidx.preference.PreferenceScreen;

import com.android.inputmethod.latin.R;
import com.android.inputmethod.pinyin.PinyinModelManager;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Picks a language to add. One with several layouts goes on to pick them; one
 * that needs downloaded data (Pinyin) asks to download it first, and is added
 * only if the user agrees.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
public final class AddLanguageFragment extends CustomPreferenceFragment {
    private KeyboardLanguages mLanguages;

    @Override
    public void onCreate(final Bundle icicle) {
        super.onCreate(icicle);
        setHasOptionsMenu(true);
        final Context context = requireContext();
        mLanguages = new KeyboardLanguages(context);
        final PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(context);
        for (final String language : mLanguages.getLanguages(false)) {
            final Preference pref = new Preference(context);
            pref.setTitle(mLanguages.getLanguageName(language));
            pref.setPersistent(false);
            final List<KeyboardLanguages.Layout> layouts = mLanguages.getLayouts(language);
            if (layouts.size() > 1) {
                pref.setFragment(LanguageLayoutsFragment.class.getName());
                pref.getExtras().putString(LanguageLayoutsFragment.ARG_LANGUAGE, language);
                pref.getExtras().putBoolean(LanguageLayoutsFragment.ARG_ADDING, true);
            } else {
                pref.setOnPreferenceClickListener(p -> {
                    add(language, layouts.get(0));
                    return true;
                });
            }
            screen.addPreference(pref);
        }
        setPreferenceScreen(screen);
    }

    @Override
    public void onCreateOptionsMenu(final Menu menu, final MenuInflater inflater) {
        final SearchView search = new SearchView(requireContext());
        search.setQueryHint(getString(R.string.languages_search));
        search.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(final String query) {
                return true;
            }

            @Override
            public boolean onQueryTextChange(final String query) {
                filter(query);
                return true;
            }
        });
        final MenuItem item = menu.add(R.string.languages_search).setActionView(search);
        item.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
    }

    private void filter(final String query) {
        final Locale locale = getResources().getConfiguration().getLocales().get(0);
        final String needle = query.trim().toLowerCase(locale);
        final PreferenceScreen screen = getPreferenceScreen();
        for (int i = 0; i < screen.getPreferenceCount(); i++) {
            final Preference pref = screen.getPreference(i);
            pref.setVisible(needle.isEmpty()
                    || pref.getTitle().toString().toLowerCase(locale).contains(needle));
        }
    }

    private void add(final String language, final KeyboardLanguages.Layout layout) {
        final Context context = requireContext();
        final String script = layout.mPinyinScript;
        if (script == null || PinyinModelManager.isInstalled(context, script)) {
            mLanguages.setLayouts(Collections.singletonMap(language,
                    Collections.singleton(layout.mId)));
            getParentFragmentManager().popBackStack();
            return;
        }
        new MaterialAlertDialogBuilder(context)
                .setTitle(getString(R.string.pinyin_model_prompt_title, layout.mFullName))
                .setMessage(R.string.pinyin_model_prompt_message)
                .setPositiveButton(R.string.pinyin_model_prompt_download, (dialog, which) -> {
                    PinyinModelManager.installOrUpdate(context, script);
                    mLanguages.setLayouts(Collections.singletonMap(language,
                            Collections.singleton(layout.mId)));
                    getParentFragmentManager().popBackStack();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
