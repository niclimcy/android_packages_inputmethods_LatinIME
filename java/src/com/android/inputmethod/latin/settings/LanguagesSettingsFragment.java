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
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.RequiresApi;
import androidx.preference.CheckBoxPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;
import androidx.preference.PreferenceViewHolder;

import com.android.inputmethod.latin.R;
import com.android.inputmethod.pinyin.PinyinModelManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The languages this keyboard types in, each with its added layouts, and an
 * "Add keyboard" entry, in place of the system subtype picker. Tapping a
 * language with several layouts picks them; edit mode selects languages to
 * remove. A language that needs downloaded data (Pinyin) shows its download
 * state, and tapping it downloads, updates or retries as the state says.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
public final class LanguagesSettingsFragment extends CustomPreferenceFragment
        implements PinyinModelManager.Listener {
    private static final String STATE_EDITING = "editing";
    private static final String STATE_CHECKED = "checked";

    private KeyboardLanguages mLanguages;
    private boolean mEditing;
    // Languages selected for removal in edit mode.
    private final Set<String> mChecked = new HashSet<>();
    private final OnBackPressedCallback mExitEditMode = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            setEditing(false);
        }
    };

    @Override
    public void onCreate(final Bundle icicle) {
        super.onCreate(icicle);
        setHasOptionsMenu(true);
        mLanguages = new KeyboardLanguages(requireContext());
        setPreferenceScreen(getPreferenceManager().createPreferenceScreen(requireContext()));
        requireActivity().getOnBackPressedDispatcher().addCallback(this, mExitEditMode);
        if (icicle != null && icicle.getBoolean(STATE_EDITING)) {
            mChecked.addAll(icicle.getStringArrayList(STATE_CHECKED));
            mEditing = true;
            mExitEditMode.setEnabled(true);
        }
    }

    @Override
    public void onSaveInstanceState(final Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_EDITING, mEditing);
        outState.putStringArrayList(STATE_CHECKED, new ArrayList<>(mChecked));
    }

    @Override
    public void onResume() {
        super.onResume();
        PinyinModelManager.addListener(this);
        rebuild();
        final Set<String> installed = new HashSet<>();
        for (final String language : mLanguages.getLanguages(true)) {
            for (final KeyboardLanguages.Layout layout : mLanguages.getLayouts(language)) {
                if (layout.mEnabled && layout.mPinyinScript != null
                        && PinyinModelManager.isInstalled(requireContext(), layout.mPinyinScript)) {
                    installed.add(layout.mPinyinScript);
                }
            }
        }
        if (!installed.isEmpty()) {
            PinyinModelManager.checkForUpdates(requireContext(), installed);
        }
    }

    @Override
    public void onPause() {
        PinyinModelManager.removeListener(this);
        super.onPause();
    }

    @Override
    public void onStateChanged() {
        rebuild();
    }

    @Override
    public void onCreateOptionsMenu(final Menu menu, final MenuInflater inflater) {
        final MenuItem item;
        if (mEditing) {
            item = menu.add(R.string.languages_remove)
                    .setIcon(R.drawable.ic_delete)
                    .setEnabled(!mChecked.isEmpty())
                    .setOnMenuItemClickListener(i -> {
                        removeChecked();
                        return true;
                    });
        } else {
            // Edit mode only removes languages, and the last one cannot go.
            if (!mLanguages.isImeEnabled() || mLanguages.getLanguages(true).size() < 2) {
                return;
            }
            item = menu.add(R.string.languages_edit)
                    .setIcon(R.drawable.ic_edit)
                    .setOnMenuItemClickListener(i -> {
                        setEditing(true);
                        return true;
                    });
        }
        item.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
    }

    private void setEditing(final boolean editing) {
        mEditing = editing;
        mChecked.clear();
        mExitEditMode.setEnabled(editing);
        requireActivity().invalidateOptionsMenu();
        rebuild();
    }

    private void removeChecked() {
        final Map<String, Set<String>> removals = new HashMap<>();
        for (final String language : mChecked) {
            removals.put(language, new HashSet<>());
        }
        if (!mLanguages.setLayouts(removals)) {
            Toast.makeText(requireContext(), R.string.languages_keep_one, Toast.LENGTH_SHORT)
                    .show();
            return;
        }
        setEditing(false);
    }

    private void rebuild() {
        final Context context = getContext();
        if (context == null) {
            return;
        }
        // The language count decides whether the edit action shows.
        requireActivity().invalidateOptionsMenu();
        final PreferenceScreen screen = getPreferenceScreen();
        screen.removeAll();
        final boolean imeEnabled = mLanguages.isImeEnabled();
        if (!imeEnabled) {
            final Preference off = new Preference(context);
            off.setTitle(R.string.languages_ime_disabled);
            off.setSummary(R.string.languages_ime_disabled_summary);
            off.setPersistent(false);
            off.setIntent(new Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS));
            screen.addPreference(off);
        }
        final PreferenceCategory header = new PreferenceCategory(context);
        header.setTitle(R.string.languages_header);
        screen.addPreference(header);
        for (final String language : mLanguages.getLanguages(true)) {
            final List<KeyboardLanguages.Layout> layouts = mLanguages.getLayouts(language);
            // The first added layout whose data needs attention speaks for the language.
            String script = null;
            CharSequence status = null;
            for (final KeyboardLanguages.Layout layout : layouts) {
                if (layout.mEnabled && layout.mPinyinScript != null) {
                    status = LanguageLayoutsFragment.getPinyinStatus(context,
                            layout.mPinyinScript);
                    if (status != null) {
                        script = layout.mPinyinScript;
                        break;
                    }
                }
            }
            final String pendingScript = script;
            final Preference pref;
            if (mEditing) {
                final CheckBoxPreference check = new CheckBoxPreference(context);
                // Leading, in the icon column, as a selection list's checkboxes are.
                check.setLayoutResource(R.layout.preference_checkbox_leading);
                check.setChecked(mChecked.contains(language));
                check.setOnPreferenceChangeListener((p, checked) -> {
                    if ((Boolean) checked) {
                        mChecked.add(language);
                    } else {
                        mChecked.remove(language);
                    }
                    requireActivity().invalidateOptionsMenu();
                    return true;
                });
                pref = check;
            } else {
                pref = new Preference(context);
                if (layouts.size() > 1) {
                    pref.setFragment(LanguageLayoutsFragment.class.getName());
                    pref.getExtras().putString(LanguageLayoutsFragment.ARG_LANGUAGE, language);
                } else if (status != null && !PinyinModelManager.isDownloading(script)) {
                    pref.setOnPreferenceClickListener(p -> {
                        PinyinModelManager.installOrUpdate(context, pendingScript);
                        return true;
                    });
                } else {
                    pref.setSelectable(false);
                }
            }
            pref.setTitle(mLanguages.getLanguageName(language));
            pref.setSummary(status != null ? status : mLanguages.getEnabledLayoutNames(language));
            pref.setPersistent(false);
            screen.addPreference(pref);
        }
        if (!mEditing && imeEnabled) {
            final ButtonPreference add = new ButtonPreference(context, () ->
                    ((SettingsBaseActivity) requireActivity()).startFragment(
                            new AddLanguageFragment(), getString(R.string.languages_add_keyboard)));
            add.setTitle(R.string.languages_add_keyboard);
            add.setPersistent(false);
            screen.addPreference(add);
        }
    }

    @Override
    protected boolean isCard(final Preference pref) {
        return super.isCard(pref) && !(pref instanceof ButtonPreference);
    }

    /** A tonal button below the language cards; the button, not the row, is tapped. */
    private static final class ButtonPreference extends Preference {
        private final Runnable mAction;

        ButtonPreference(final Context context, final Runnable action) {
            super(context);
            mAction = action;
            setLayoutResource(R.layout.preference_button);
            setSelectable(false);
        }

        @Override
        public void onBindViewHolder(final PreferenceViewHolder holder) {
            super.onBindViewHolder(holder);
            holder.findViewById(android.R.id.title).setOnClickListener(v -> mAction.run());
        }
    }
}
