# harper-jni

Offline English grammar checking for the spell checker, using [Harper](https://github.com/Automattic/harper) (Apache-2.0). Spelling is left to the keyboard's own dictionaries, so only grammar-type lints are returned.

Build the Android library before building the APK (needs Rust, `cargo-ndk` and the Android NDK):

    rustup target add aarch64-linux-android
    cargo install cargo-ndk
    ANDROID_NDK_HOME=$ANDROID_HOME/ndk/28.2.13676358 cargo ndk -t arm64-v8a -o jniLibs build --release

Gradle packs everything under `jniLibs/`. If the library is missing for a CPU type, the keyboard falls back to the built-in rules in `GrammarChecker.java`.

The first check takes several seconds while Harper builds its word lists, so `HarperNative` warms it up in the background and skips Harper until that is done.
