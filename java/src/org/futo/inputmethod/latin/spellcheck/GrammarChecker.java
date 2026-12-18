/*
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

package org.futo.inputmethod.latin.spellcheck;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A small, rule-based grammar checker for English. It looks at pairs of neighbouring words and
 * flags a handful of mistakes that are very likely to be wrong, such as a doubled word,
 * "a" before a vowel sound, "your" for "you're" or "could of".
 *
 * It is deliberately conservative. A missed mistake costs little, a wrong underline is annoying.
 */
public final class GrammarChecker {
    /** One flagged span with the text that should replace it. */
    public static final class Issue {
        public final int mStart;
        public final int mLength;
        public final String[] mSuggestions;

        public Issue(final int start, final int length, final String suggestion) {
            mStart = start;
            mLength = length;
            mSuggestions = new String[]{suggestion};
        }
    }

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+(?:['’][\\p{L}]+)*");

    private static final Set<String> ALLOWED_DOUBLES = new HashSet<>(Arrays.asList(
            "had", "that", "bye", "very", "so", "no", "ha", "yeah", "hey", "ok", "okay", "knock"));

    // Words that start with a vowel letter but a consonant sound, so they take "a".
    private static final String[] A_BEFORE_VOWEL_LETTER = {
            "uni", "use", "usu", "uti", "ubi", "ura", "uro", "uk", "eu", "one", "once", "ewe"};
    // Words that start with "h" but a vowel sound, so they take "an".
    private static final Set<String> AN_BEFORE_SILENT_H = new HashSet<>(Arrays.asList(
            "hour", "hours", "hourly", "honest", "honestly", "honesty", "honor", "honour",
            "honorable", "honourable", "heir", "heirs", "heiress"));

    // Pairs "first second" -> replacement for the pair, matched case-insensitively.
    private static final Map<String, String> PAIR_FIXES = new HashMap<>();
    private static void fix(final String replacement, final String first, final String... seconds) {
        for (final String second : seconds) {
            PAIR_FIXES.put(first + " " + second, replacement.replace("%", second));
        }
    }
    static {
        fix("you're %", "your", "going", "doing", "being", "not", "welcome", "gonna", "a", "an",
                "so", "always", "never", "really");
        fix("your %", "you're", "name", "own", "car", "house", "phone", "email", "mom", "dad",
                "friend", "friends", "family", "turn", "order", "account", "team", "life", "job");
        fix("it's %", "its", "a", "an", "the", "not", "been", "going", "very", "so", "also",
                "still", "really", "okay", "ok", "because");
        fix("its %", "it's", "own", "owner", "purpose", "value", "size");
        fix("there %", "their", "is", "are", "was", "were");
        fix("they're %", "their", "going", "not", "gonna", "always", "never");
        fix("their %", "there", "own", "car", "house", "home", "phone", "friends", "family",
                "kids", "children", "team", "money", "job", "jobs");
        fix("they're %", "there", "going", "gonna");
        fix("their %", "they're", "own", "car", "house", "home", "phone", "friends", "family",
                "kids", "children", "team", "money", "job", "jobs");
        for (final String w : new String[]{"more", "less", "better", "worse", "rather", "fewer",
                "greater", "bigger", "smaller", "larger", "older", "younger", "faster", "slower",
                "higher", "lower"}) {
            PAIR_FIXES.put(w + " then", w + " than");
        }
        for (final String w : new String[]{"could", "should", "would", "must", "might"}) {
            PAIR_FIXES.put(w + " of", w + " have");
        }
        for (final String w : new String[]{"he", "she", "it"}) {
            PAIR_FIXES.put(w + " don't", w + " doesn't");
            PAIR_FIXES.put(w + " dont", w + " doesn't");
        }
        for (final String w : new String[]{"they", "we", "you"}) {
            PAIR_FIXES.put(w + " doesn't", w + " don't");
            PAIR_FIXES.put(w + " was", w + " were");
        }
    }

    private static final class Token {
        final int mStart;
        final int mEnd;
        final String mText;
        Token(final int start, final int end, final String text) {
            mStart = start;
            mEnd = end;
            mText = text;
        }
    }

    /** Whether grammar checking is available for this locale. */
    public static boolean supportsLocale(final Locale locale) {
        return locale != null && "en".equals(locale.getLanguage());
    }

    /**
     * Grammar issues from Harper where it is available, topped up with the built-in rules for
     * anything Harper did not already flag.
     */
    public static List<Issue> checkAll(final CharSequence text) {
        final List<Issue> issues = new ArrayList<>();
        final String s = text == null ? "" : text.toString();
        for (final Issue harper : HarperNative.check(s)) {
            // Harper flags correct uses such as "that that" and "had had".
            final String original = s.substring(harper.mStart, harper.mStart + harper.mLength)
                    .toLowerCase(Locale.ENGLISH);
            if (original.equals("that that") || original.equals("had had")) continue;
            issues.add(harper);
        }
        final int harperCount = issues.size();
        for (final Issue rule : check(text)) {
            boolean overlaps = false;
            for (int i = 0; i < harperCount; ++i) {
                final Issue h = issues.get(i);
                if (rule.mStart < h.mStart + h.mLength && h.mStart < rule.mStart + rule.mLength) {
                    overlaps = true;
                    break;
                }
            }
            if (!overlaps) issues.add(rule);
        }
        final int knownCount = issues.size();
        for (final Issue confusable : ConfusableChecker.check(text)) {
            boolean overlaps = false;
            for (int i = 0; i < knownCount; ++i) {
                final Issue k = issues.get(i);
                if (confusable.mStart < k.mStart + k.mLength
                        && k.mStart < confusable.mStart + confusable.mLength) {
                    overlaps = true;
                    break;
                }
            }
            if (!overlaps) issues.add(confusable);
        }
        final int beforeModel = issues.size();
        for (final Issue fix : MindTypeChecker.check(text)) {
            boolean overlaps = false;
            for (int i = 0; i < beforeModel; ++i) {
                final Issue k = issues.get(i);
                if (fix.mStart < k.mStart + k.mLength && k.mStart < fix.mStart + fix.mLength) {
                    overlaps = true;
                    break;
                }
            }
            if (!overlaps) issues.add(fix);
        }
        return issues;
    }

    public static List<Issue> check(final CharSequence text) {
        final List<Issue> issues = new ArrayList<>();
        if (text == null || text.length() == 0) return issues;
        final String s = text.toString();

        final List<Token> tokens = new ArrayList<>();
        final Matcher m = WORD.matcher(s);
        while (m.find()) {
            tokens.add(new Token(m.start(), m.end(), m.group()));
        }

        for (int i = 0; i < tokens.size(); ++i) {
            final Token a = tokens.get(i);
            checkLoneI(s, a, issues);
            if (i + 1 >= tokens.size()) continue;
            final Token b = tokens.get(i + 1);
            if (!onlyWhitespaceBetween(s, a.mEnd, b.mStart)) continue;
            if (checkDouble(s, a, b, issues)) continue;
            if (checkArticle(s, a, b, issues)) continue;
            checkPair(s, a, b, issues);
        }
        return issues;
    }

    private static boolean onlyWhitespaceBetween(final String s, final int from, final int to) {
        if (to <= from) return false;
        for (int i = from; i < to; ++i) {
            if (!Character.isWhitespace(s.charAt(i))) return false;
        }
        return true;
    }

    private static void checkLoneI(final String s, final Token t, final List<Issue> issues) {
        final String w = t.mText;
        if (w.equals("i")) {
            issues.add(new Issue(t.mStart, w.length(), "I"));
        } else if (w.length() > 2 && w.charAt(0) == 'i'
                && (w.charAt(1) == '\'' || w.charAt(1) == '’')) {
            final String rest = w.substring(2).toLowerCase(Locale.ENGLISH);
            if (rest.equals("m") || rest.equals("ll") || rest.equals("ve") || rest.equals("d")) {
                issues.add(new Issue(t.mStart, w.length(), "I" + w.substring(1)));
            }
        }
    }

    private static boolean checkDouble(final String s, final Token a, final Token b,
            final List<Issue> issues) {
        if (!a.mText.equalsIgnoreCase(b.mText)) return false;
        final String lower = a.mText.toLowerCase(Locale.ENGLISH);
        if (ALLOWED_DOUBLES.contains(lower)) return false;
        if (Character.isDigit(a.mText.charAt(0))) return false;
        issues.add(new Issue(a.mStart, b.mEnd - a.mStart, a.mText));
        return true;
    }

    private static boolean checkArticle(final String s, final Token a, final Token b,
            final List<Issue> issues) {
        final String article = a.mText.toLowerCase(Locale.ENGLISH);
        if (!article.equals("a") && !article.equals("an")) return false;
        final String next = b.mText;
        final char first = next.charAt(0);
        if (!Character.isLetter(first)) return false;
        // Acronyms such as "an FBI agent" or "a UFO" depend on how they are said.
        if (next.length() > 1 && next.equals(next.toUpperCase(Locale.ENGLISH))) return false;
        final String nextLower = next.toLowerCase(Locale.ENGLISH);

        final boolean vowelSound = startsWithVowelSound(nextLower);
        final boolean consonantH = nextLower.charAt(0) == 'h';
        final String wanted;
        if (article.equals("a") && vowelSound) {
            wanted = "an";
        } else if (article.equals("an") && !vowelSound && !consonantH) {
            wanted = "a";
        } else {
            return false;
        }
        final String replacement = matchCase(a.mText, wanted) + s.substring(a.mEnd, b.mStart) + next;
        issues.add(new Issue(a.mStart, b.mEnd - a.mStart, replacement));
        return true;
    }

    private static boolean startsWithVowelSound(final String lower) {
        final char c = lower.charAt(0);
        if (AN_BEFORE_SILENT_H.contains(lower)) return true;
        if ("aeiou".indexOf(c) < 0) return false;
        for (final String prefix : A_BEFORE_VOWEL_LETTER) {
            if (lower.startsWith(prefix)) return false;
        }
        return true;
    }

    private static void checkPair(final String s, final Token a, final Token b,
            final List<Issue> issues) {
        final String key = (a.mText + " " + b.mText).toLowerCase(Locale.ENGLISH)
                .replace('’', '\'');
        final String replacement = PAIR_FIXES.get(key);
        if (replacement == null) return;
        final String fixed = matchCase(a.mText, replacement);
        issues.add(new Issue(a.mStart, b.mEnd - a.mStart, fixed));
    }

    /** Capitalise the replacement if the original started with a capital letter. */
    private static String matchCase(final String original, final String replacement) {
        if (original.isEmpty() || replacement.isEmpty()) return replacement;
        if (Character.isUpperCase(original.charAt(0))) {
            return Character.toUpperCase(replacement.charAt(0)) + replacement.substring(1);
        }
        return replacement;
    }
}
