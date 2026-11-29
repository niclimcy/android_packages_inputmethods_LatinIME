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
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.InputMethodSubtype;

import androidx.annotation.RequiresApi;
import androidx.preference.PreferenceManager;

import com.android.inputmethod.latin.R;
import com.android.inputmethod.latin.RichInputMethodManager;
import com.android.inputmethod.latin.common.LocaleUtils;
import com.android.inputmethod.latin.utils.AdditionalSubtypeUtils;
import com.android.inputmethod.latin.utils.SubtypeLocaleUtils;
import com.android.inputmethod.pinyin.PinyinModelManager;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The keyboard languages the Languages screens add and remove. A language is a
 * subtype locale, except that Chinese is one language whose scripts (zh_CN,
 * zh_TW) are its layouts. A language's layouts are its built-in subtypes plus,
 * for a language that types Latin letters, the predefined layouts, created as
 * additional subtypes (the ones "Custom input styles" makes) when first added.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
final class KeyboardLanguages {
    private static final String CHINESE = "zh";

    static final class Layout {
        /** Unique across languages: locale and keyboard layout set. */
        final String mId;
        final String mLocale;
        final String mLayoutSet;
        /** The name within its language, e.g. "Dvorak" or "Simplified". */
        final String mName;
        /** The name on its own, e.g. "Chinese (Simplified)". */
        final String mFullName;
        /** The Pinyin model it needs, or null. */
        final String mPinyinScript;
        // Null until a predefined layout is first added.
        final InputMethodSubtype mSubtype;
        final boolean mEnabled;

        Layout(final String locale, final String layoutSet, final String name,
                final String fullName, final InputMethodSubtype subtype, final boolean enabled) {
            mId = locale + ":" + layoutSet;
            mLocale = locale;
            mLayoutSet = layoutSet;
            mName = name;
            mFullName = fullName;
            mPinyinScript = PinyinModelManager.getScript(
                    LocaleUtils.constructLocaleFromString(locale));
            mSubtype = subtype;
            mEnabled = enabled;
        }
    }

    private final Context mContext;
    private final RichInputMethodManager mRichImm;
    private final InputMethodManager mImm;

    KeyboardLanguages(final Context context) {
        mContext = context;
        RichInputMethodManager.init(context);
        mRichImm = RichInputMethodManager.getInstance();
        mImm = mRichImm.getInputMethodManager();
    }

    // Not cached: adding a layout can change the subtype list.
    private InputMethodInfo getImi() {
        return mRichImm.getInputMethodInfoOfThisIme();
    }

    private List<InputMethodSubtype> getSubtypes() {
        final InputMethodInfo imi = getImi();
        final List<InputMethodSubtype> subtypes = new ArrayList<>();
        for (int i = 0; i < imi.getSubtypeCount(); i++) {
            final InputMethodSubtype subtype = imi.getSubtypeAt(i);
            if (!subtype.isAuxiliary()) {
                subtypes.add(subtype);
            }
        }
        return subtypes;
    }

    private Set<Integer> getEnabledIds() {
        final Set<Integer> ids = new LinkedHashSet<>();
        for (final InputMethodSubtype subtype : mImm.getEnabledInputMethodSubtypeList(
                getImi(), true /* allowsImplicitlySelectedSubtypes */)) {
            ids.add(subtype.hashCode());
        }
        return ids;
    }

    /**
     * Whether this keyboard is turned on in system settings. The system keeps a
     * keyboard's chosen subtypes in its entry there, so until then they cannot
     * be chosen, only the implicit ones for the system language apply.
     */
    boolean isImeEnabled() {
        final String id = getImi().getId();
        for (final InputMethodInfo imi : mImm.getEnabledInputMethodList()) {
            if (imi.getId().equals(id)) {
                return true;
            }
        }
        return false;
    }

    private static String getLanguage(final InputMethodSubtype subtype) {
        final String locale = subtype.getLocale();
        return LocaleUtils.constructLocaleFromString(locale).getLanguage().equals(CHINESE)
                ? CHINESE : locale;
    }

    /** The first built-in subtype of each language, which names it. */
    private Map<String, InputMethodSubtype> getBaseSubtypes() {
        final Map<String, InputMethodSubtype> base = new LinkedHashMap<>();
        for (final InputMethodSubtype subtype : getSubtypes()) {
            if (!AdditionalSubtypeUtils.isAdditionalSubtype(subtype)) {
                base.putIfAbsent(getLanguage(subtype), subtype);
            }
        }
        return base;
    }

    String getLanguageName(final String language) {
        if (SubtypeLocaleUtils.NO_LANGUAGE.equals(language) || CHINESE.equals(language)) {
            return SubtypeLocaleUtils.getSubtypeLocaleDisplayNameInSystemLocale(language);
        }
        // The subtype label, not the locale's name: "English (US)" rather than
        // "English (United States)", matching what the keyboard switcher shows.
        return SubtypeLocaleUtils.getSubtypeDisplayNameInSystemLocale(
                getBaseSubtypes().get(language));
    }

    /** Languages, sorted by name; {@code added} picks added or not added. */
    List<String> getLanguages(final boolean added) {
        final Set<String> addedLanguages = new LinkedHashSet<>();
        final Set<Integer> enabled = getEnabledIds();
        for (final InputMethodSubtype subtype : getSubtypes()) {
            if (enabled.contains(subtype.hashCode())) {
                addedLanguages.add(getLanguage(subtype));
            }
        }
        final List<String> languages = new ArrayList<>();
        final Map<String, String> names = new HashMap<>();
        for (final String language : getBaseSubtypes().keySet()) {
            if (addedLanguages.contains(language) == added) {
                languages.add(language);
                names.put(language, getLanguageName(language));
            }
        }
        final Collator collator = Collator.getInstance();
        languages.sort((a, b) -> collator.compare(names.get(a), names.get(b)));
        return languages;
    }

    /** Built-in layouts first, then the predefined ones a Latin-script language can use. */
    List<Layout> getLayouts(final String language) {
        final String languageName = getLanguageName(language);
        final Set<Integer> enabled = getEnabledIds();
        final Map<String, Layout> layouts = new LinkedHashMap<>();
        boolean asciiCapable = false;
        for (final InputMethodSubtype subtype : getSubtypes()) {
            if (!getLanguage(subtype).equals(language)) {
                continue;
            }
            asciiCapable |= subtype.isAsciiCapable();
            final String fullName = SubtypeLocaleUtils.getSubtypeDisplayNameInSystemLocale(subtype);
            final Layout layout = new Layout(subtype.getLocale(),
                    SubtypeLocaleUtils.getKeyboardLayoutSetName(subtype),
                    getLayoutName(subtype, fullName, languageName), fullName, subtype,
                    enabled.contains(subtype.hashCode()));
            layouts.putIfAbsent(layout.mId, layout);
        }
        // Chinese is not ASCII capable, so a language reaching here is one locale.
        if (asciiCapable) {
            for (final String layoutSet
                    : mContext.getResources().getStringArray(R.array.predefined_layouts)) {
                final String name = SubtypeLocaleUtils.getKeyboardLayoutSetDisplayName(layoutSet);
                final Layout layout = new Layout(language, layoutSet, name,
                        languageName + " (" + name + ")", null, false);
                layouts.putIfAbsent(layout.mId, layout);
            }
        }
        return new ArrayList<>(layouts.values());
    }

    private static String getLayoutName(final InputMethodSubtype subtype, final String fullName,
            final String languageName) {
        // A language's own layout is named by its label: "Hindi (Compact)" -> "Compact",
        // "Chinese (Simplified)" -> "Simplified".
        final String prefix = languageName + " (";
        if (fullName.startsWith(prefix) && fullName.endsWith(")")) {
            return fullName.substring(prefix.length(), fullName.length() - 1);
        }
        final String predefined = SubtypeLocaleUtils.getKeyboardLayoutSetDisplayName(subtype);
        return predefined != null ? predefined : fullName;
    }

    /** The added layouts' names, for a language's summary. */
    String getEnabledLayoutNames(final String language) {
        final List<String> names = new ArrayList<>();
        for (final Layout layout : getLayouts(language)) {
            if (layout.mEnabled) {
                names.add(layout.mName);
            }
        }
        return String.join(", ", names);
    }

    /**
     * Turns on exactly the given layouts ({@link Layout#mId}) of each given
     * language; an empty set removes the language. Deletes Pinyin data no
     * added layout uses. False, changing nothing, if no language would be left
     * or this keyboard is turned off.
     */
    boolean setLayouts(final Map<String, Set<String>> layoutsByLanguage) {
        // The system would drop the change, and the data of the layouts it
        // failed to add would then look unused and be deleted.
        if (!isImeEnabled()) {
            return false;
        }
        final Set<Integer> ids = getEnabledIds();
        final List<InputMethodSubtype> additional =
                new ArrayList<>(Arrays.asList(mRichImm.getAdditionalSubtypes()));
        boolean additionalChanged = false;
        final Set<String> touchedScripts = new LinkedHashSet<>();
        for (final Map.Entry<String, Set<String>> entry : layoutsByLanguage.entrySet()) {
            for (final Layout layout : getLayouts(entry.getKey())) {
                final boolean wanted = entry.getValue().contains(layout.mId);
                if (layout.mPinyinScript != null) {
                    touchedScripts.add(layout.mPinyinScript);
                }
                InputMethodSubtype subtype = layout.mSubtype;
                if (subtype == null) {
                    if (!wanted) {
                        continue;
                    }
                    subtype = AdditionalSubtypeUtils.createAsciiEmojiCapableAdditionalSubtype(
                            layout.mLocale, layout.mLayoutSet);
                    additional.add(subtype);
                    additionalChanged = true;
                }
                if (wanted) {
                    ids.add(subtype.hashCode());
                } else {
                    ids.remove(subtype.hashCode());
                    // A layout turned off is forgotten, as if never added.
                    if (AdditionalSubtypeUtils.isAdditionalSubtype(subtype)) {
                        final int id = subtype.hashCode();
                        additionalChanged |= additional.removeIf(s -> s.hashCode() == id);
                    }
                }
            }
        }
        // An empty list resets to the system's implicit choice rather than removing all.
        if (ids.isEmpty()) {
            return false;
        }
        if (additionalChanged) {
            final InputMethodSubtype[] array = additional.toArray(new InputMethodSubtype[0]);
            Settings.writePrefAdditionalSubtypes(
                    PreferenceManager.getDefaultSharedPreferences(mContext),
                    AdditionalSubtypeUtils.createPrefSubtypes(array));
            // Before enabling: the system ignores ids of subtypes it does not know yet.
            mRichImm.setAdditionalInputMethodSubtypes(array);
        }
        mImm.setExplicitlyEnabledInputMethodSubtypes(getImi().getId(),
                ids.stream().mapToInt(Integer::intValue).toArray());
        // Settings shares the keyboard's process, so its cached list is now stale.
        mRichImm.refreshSubtypeCaches();

        for (final String language : getLanguages(true)) {
            for (final Layout layout : getLayouts(language)) {
                if (layout.mEnabled) {
                    touchedScripts.remove(layout.mPinyinScript);
                }
            }
        }
        for (final String script : touchedScripts) {
            if (PinyinModelManager.isInstalled(mContext, script)
                    || PinyinModelManager.isDownloading(script)) {
                PinyinModelManager.delete(mContext, script);
            }
        }
        return true;
    }
}
