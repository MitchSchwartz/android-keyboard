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

import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * Bridge to Harper (https://github.com/Automattic/harper, Apache-2.0), an offline English grammar
 * checker built from native/harper-jni. The library is only packaged for some CPU types; where it
 * is missing, {@link #isAvailable()} is false and callers fall back to the built-in rules.
 */
public final class HarperNative {
    private static final String TAG = HarperNative.class.getSimpleName();
    private static final int MAX_TEXT_LENGTH = 3000;

    private static boolean sLoaded;
    private static boolean sLoadTried;
    // Harper takes several seconds to set up the first time. Until that has finished it is
    // skipped, so a slow start never holds up ordinary spell checking.
    private static final java.util.concurrent.atomic.AtomicBoolean sWarmUpStarted =
            new java.util.concurrent.atomic.AtomicBoolean();
    private static volatile boolean sReady;

    private HarperNative() {}

    private static native String[] check(String text);
    private static native void warmUp();

    public static synchronized boolean isAvailable() {
        if (!sLoadTried) {
            sLoadTried = true;
            try {
                System.loadLibrary("futo_harper");
                sLoaded = true;
            } catch (final UnsatisfiedLinkError e) {
                Log.i(TAG, "Harper is not available on this device: " + e.getMessage());
            }
        }
        return sLoaded;
    }

    /** Builds Harper's dictionary and rules on a background thread so the first check is quick. */
    public static void warmUpInBackground() {
        if (!sWarmUpStarted.compareAndSet(false, true)) return;
        new Thread(() -> {
            if (!isAvailable()) return;
            final long start = System.currentTimeMillis();
            try {
                warmUp();
                sReady = true;
                Log.i(TAG, "Harper ready in " + (System.currentTimeMillis() - start) + " ms");
            } catch (final Throwable t) {
                Log.w(TAG, "Harper warm-up failed", t);
            }
        }, "HarperWarmUp").start();
    }

    /** Returns grammar issues, or an empty list if Harper is not available. */
    public static List<GrammarChecker.Issue> check(final CharSequence text) {
        final List<GrammarChecker.Issue> issues = new ArrayList<>();
        if (text == null || text.length() == 0 || text.length() > MAX_TEXT_LENGTH
                || !isAvailable()) {
            return issues;
        }
        if (!sReady) {
            warmUpInBackground();
            return issues;
        }
        final String s = text.toString();
        try {
            final String[] triples = check(s);
            if (triples == null) return issues;
            for (int i = 0; i + 2 < triples.length; i += 3) {
                final int offset = Integer.parseInt(triples[i]);
                final int length = Integer.parseInt(triples[i + 1]);
                if (offset < 0 || length <= 0 || offset + length > s.length()) continue;
                issues.add(new GrammarChecker.Issue(offset, length, triples[i + 2]));
            }
        } catch (final Throwable t) {
            Log.w(TAG, "Harper check failed", t);
        }
        return issues;
    }
}
