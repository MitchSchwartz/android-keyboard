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

import android.content.Context;
import android.util.Log;

import org.futo.inputmethod.latin.xlm.LanguageModel;
import org.futo.inputmethod.latin.xlm.ModelInfoLoader;
import org.futo.inputmethod.latin.xlm.ModelPaths;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds words that are real but wrong for the sentence, such as "your" for "you're" or "then" for
 * "than". For each such word it asks the keyboard's own language model how likely the whole
 * sentence is with each alternative, and flags the word when another version is clearly likelier.
 */
public final class ConfusableChecker {
    private static final String TAG = ConfusableChecker.class.getSimpleName();

    // How many log-probability points a different word has to win by before it is flagged.
    // Chosen on a small test set: wrong sentences usually differ by 4 or more, correct ones almost
    // never by 3.
    private static final float MARGIN = 3.0f;
    private static final int MAX_SENTENCE_CHARS = 240;
    private static final int MAX_SCORED_VARIANTS_PER_CALL = 40;

    private static final String[][] SETS = {
            {"your", "you're"},
            {"its", "it's"},
            {"their", "there", "they're"},
            {"then", "than"},
            {"to", "too"},
            {"lose", "loose"},
            {"affect", "effect"},
            {"whose", "who's"},
            {"weather", "whether"},
            {"quiet", "quite"},
    };
    private static final Map<String, List<String>> ALTERNATIVES = new HashMap<>();
    static {
        for (final String[] set : SETS) {
            for (final String word : set) {
                final List<String> others = new ArrayList<>();
                for (final String other : set) if (!other.equals(word)) others.add(other);
                ALTERNATIVES.put(word, others);
            }
        }
    }

    private static final Pattern WORD = Pattern.compile("[\\p{L}]+(?:['’][\\p{L}]+)?");
    private static final Pattern SENTENCE_END = Pattern.compile("[.!?]+(?:\\s+|$)|\\n+");

    private static final AtomicBoolean sWarmUpStarted = new AtomicBoolean();
    private static volatile LanguageModel sModel;

    private ConfusableChecker() {}

    /** Loads the model on a background thread. Until it is ready, nothing is flagged. */
    public static void warmUpInBackground(final Context context) {
        if (!sWarmUpStarted.compareAndSet(false, true)) return;
        final Context appContext = context.getApplicationContext();
        new Thread(() -> {
            try {
                final long start = System.currentTimeMillis();
                final Map<String, ModelInfoLoader> options =
                        ModelPaths.getModelOptionsBlocking(appContext);
                final ModelInfoLoader loader = options.get("en");
                if (loader == null) {
                    Log.i(TAG, "No English model, confusable-word check is off");
                    return;
                }
                final LanguageModel model = new LanguageModel(appContext, null, loader, Locale.ENGLISH);
                if (model.loadBlocking()) {
                    sModel = model;
                    Log.i(TAG, "Confusable-word model ready in "
                            + (System.currentTimeMillis() - start) + " ms");
                }
            } catch (final Throwable t) {
                Log.w(TAG, "Confusable-word model failed to load", t);
            }
        }, "ConfusableWarmUp").start();
    }

    private static final class Candidate {
        final int mStart;
        final int mEnd;
        final String mWord;
        Candidate(final int start, final int end, final String word) {
            mStart = start;
            mEnd = end;
            mWord = word;
        }
    }

    /** Returns flagged words, or an empty list while the model is not ready. */
    public static List<GrammarChecker.Issue> check(final CharSequence text) {
        final List<GrammarChecker.Issue> issues = new ArrayList<>();
        final LanguageModel model = sModel;
        if (model == null || text == null || text.length() == 0) return issues;
        // The model was trained on straight apostrophes. Same length, so offsets stay valid.
        final String s = text.toString().replace('’', '\'');

        int budget = MAX_SCORED_VARIANTS_PER_CALL;
        int sentenceStart = 0;
        final Matcher ends = SENTENCE_END.matcher(s);
        boolean more = true;
        while (more && budget > 0) {
            final int sentenceEnd;
            if (ends.find()) {
                sentenceEnd = ends.end();
            } else {
                sentenceEnd = s.length();
                more = false;
            }
            if (sentenceEnd > sentenceStart) {
                budget -= checkSentence(model, s, sentenceStart, sentenceEnd, budget, issues);
            }
            sentenceStart = sentenceEnd;
            if (sentenceStart >= s.length()) break;
        }
        return issues;
    }

    /** Returns how many variants were scored. */
    private static int checkSentence(final LanguageModel model, final String s, final int from,
            final int to, final int budget, final List<GrammarChecker.Issue> issues) {
        final String sentence = s.substring(from, to);
        if (sentence.length() > MAX_SENTENCE_CHARS) return 0;

        final List<Candidate> candidates = new ArrayList<>();
        int wordCount = 0;
        final Matcher m = WORD.matcher(sentence);
        while (m.find()) {
            ++wordCount;
            final String lower = m.group().toLowerCase(Locale.ENGLISH);
            if (ALTERNATIVES.containsKey(lower)) {
                candidates.add(new Candidate(m.start(), m.end(), m.group()));
            }
        }
        if (candidates.isEmpty() || wordCount < 2) return 0;

        final String trimmed = sentence.trim();
        final float base = model.scoreSentence(trimmed);
        if (Float.isNaN(base)) return 0;
        int scored = 1;

        for (final Candidate c : candidates) {
            if (scored + ALTERNATIVES.get(c.mWord.toLowerCase(Locale.ENGLISH)).size() > budget) break;
            final String lower = c.mWord.toLowerCase(Locale.ENGLISH);
            float bestGain = MARGIN;
            String best = null;
            for (final String alt : ALTERNATIVES.get(lower)) {
                // A sentence-final "too" is common and reads oddly to the model without more text.
                if (lower.equals("too") && alt.equals("to") && endsSentence(sentence, c.mEnd)) {
                    continue;
                }
                final String replacement = matchCase(c.mWord, alt);
                final String variant = (sentence.substring(0, c.mStart) + replacement
                        + sentence.substring(c.mEnd)).trim();
                final float score = model.scoreSentence(variant);
                ++scored;
                if (Float.isNaN(score)) continue;
                final float gain = score - base;
                if (gain >= bestGain) {
                    bestGain = gain;
                    best = replacement;
                }
            }
            if (best != null) {
                issues.add(new GrammarChecker.Issue(from + c.mStart, c.mEnd - c.mStart, best));
            }
        }
        return scored;
    }

    private static boolean endsSentence(final String sentence, final int wordEnd) {
        for (int i = wordEnd; i < sentence.length(); ++i) {
            final char ch = sentence.charAt(i);
            if (Character.isLetterOrDigit(ch)) return false;
        }
        return true;
    }

    private static String matchCase(final String original, final String replacement) {
        if (original.length() > 1 && original.equals(original.toUpperCase(Locale.ENGLISH))) {
            return replacement.toUpperCase(Locale.ENGLISH);
        }
        if (Character.isUpperCase(original.charAt(0))) {
            return Character.toUpperCase(replacement.charAt(0)) + replacement.substring(1);
        }
        return replacement;
    }
}
