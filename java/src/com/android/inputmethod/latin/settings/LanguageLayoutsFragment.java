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
import androidx.preference.PreferenceScreen;

import com.android.inputmethod.latin.R;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Picks the layouts of one language. While adding the language, the choice is
 * applied by Done; for an added language, each change applies at once.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
public final class LanguageLayoutsFragment extends CustomPreferenceFragment {
    static final String ARG_LANGUAGE = "language";
    static final String ARG_ADDING = "adding";
    private static final String STATE_CHECKED = "checked";

    private KeyboardLanguages mLanguages;
    private String mLanguage;
    private boolean mAdding;
    // Layout ids.
    private final Set<String> mChecked = new LinkedHashSet<>();

    @Override
    public void onCreate(final Bundle icicle) {
        super.onCreate(icicle);
        final Context context = requireContext();
        mLanguages = new KeyboardLanguages(context);
        mLanguage = requireArguments().getString(ARG_LANGUAGE);
        mAdding = requireArguments().getBoolean(ARG_ADDING);
        setHasOptionsMenu(mAdding);

        final List<KeyboardLanguages.Layout> layouts = mLanguages.getLayouts(mLanguage);
        if (icicle != null) {
            mChecked.addAll(icicle.getStringArrayList(STATE_CHECKED));
        } else if (mAdding) {
            mChecked.add(layouts.get(0).mId);
        } else {
            for (final KeyboardLanguages.Layout layout : layouts) {
                if (layout.mEnabled) {
                    mChecked.add(layout.mId);
                }
            }
        }
        final PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(context);
        for (final KeyboardLanguages.Layout layout : layouts) {
            final CheckBoxPreference pref = new CheckBoxPreference(context);
            pref.setTitle(layout.mName);
            pref.setPersistent(false);
            pref.setChecked(mChecked.contains(layout.mId));
            pref.setOnPreferenceChangeListener((p, value) ->
                    onLayoutChanged(layout, (Boolean) value));
            screen.addPreference(pref);
        }
        setPreferenceScreen(screen);
    }

    @Override
    public void onSaveInstanceState(final Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putStringArrayList(STATE_CHECKED, new ArrayList<>(mChecked));
    }

    private boolean onLayoutChanged(final KeyboardLanguages.Layout layout,
            final boolean checked) {
        if (!checked && mChecked.size() == 1) {
            // Removing the language is edit mode's job, not unticking its last layout.
            Toast.makeText(requireContext(), R.string.languages_keep_one_layout,
                    Toast.LENGTH_SHORT).show();
            return false;
        }
        if (checked) {
            mChecked.add(layout.mId);
        } else {
            mChecked.remove(layout.mId);
        }
        if (!mAdding) {
            mLanguages.setLayouts(Collections.singletonMap(mLanguage, mChecked));
        }
        return true;
    }

    @Override
    public void onCreateOptionsMenu(final Menu menu, final MenuInflater inflater) {
        final MenuItem done = menu.add(R.string.languages_done)
                .setOnMenuItemClickListener(item -> {
                    mLanguages.setLayouts(Collections.singletonMap(mLanguage, mChecked));
                    // Back past the language list this was picked from.
                    getParentFragmentManager().popBackStack();
                    getParentFragmentManager().popBackStack();
                    return true;
                });
        done.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
    }
}
