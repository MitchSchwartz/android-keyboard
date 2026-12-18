# Confusable-word evaluation

Measures how well the keyboard's own language model tells apart words like your/you're, its/it's
and then/than, and how often it would flag a correct sentence.

- `good.txt`: correct sentences that contain such words (a flag here is a false alarm)
- `bad.txt`: sentences with one wrong word (a flag here is a catch)
- `lmtest.cpp`: reads sentences on stdin and prints the model's total log-probability for each
- `sim.py`: swaps each confusable word for its alternatives, runs `lmtest`, and prints false
  alarms and catches at several margins

Build `lmtest` with a small CMake file that adds `native/jni` with `EXT_BUILD=ON` and links
`jni_latinime_common_static`, then run `python3 sim.py` next to the built binary
(`./build/lmtest <model.gguf>`).

Result on the first 50 + 30 sentences, margin 3.0: 28 of 30 wrong sentences caught, 1 of 50
correct sentences flagged (a sentence-final "too", now skipped in the app).
