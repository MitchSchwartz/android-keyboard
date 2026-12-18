//! Grammar checking for the keyboard's spell checker, using Harper (Apache-2.0).
//!
//! Spelling is left to the keyboard's own dictionaries, so only grammar-type lints are returned.

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::{Mutex, OnceLock};

use harper_core::linting::{LintGroup, LintKind, Linter};
use harper_core::parsers::PlainEnglish;
use harper_core::spell::FstDictionary;
use harper_core::{Dialect, Document};

/// One finding: UTF-16 start and length of the flagged span, and the text to replace it with.
#[derive(Debug, PartialEq)]
pub struct Finding {
    pub start: usize,
    pub length: usize,
    pub replacement: String,
}

#[cfg(target_os = "android")]
fn log(message: &str) {
    use std::ffi::CString;
    if let (Ok(tag), Ok(text)) = (CString::new("HarperNative"), CString::new(message)) {
        unsafe {
            android_log_sys::__android_log_write(
                android_log_sys::LogPriority::INFO as _,
                tag.as_ptr(),
                text.as_ptr(),
            );
        }
    }
}

#[cfg(not(target_os = "android"))]
fn log(_message: &str) {}

fn linter() -> &'static Mutex<LintGroup> {
    static LINTER: OnceLock<Mutex<LintGroup>> = OnceLock::new();
    LINTER.get_or_init(|| {
        let start = std::time::Instant::now();
        log("native: building dictionary");
        let dict = FstDictionary::curated();
        log(&format!("native: dictionary built in {:?}", start.elapsed()));
        let group = LintGroup::new_curated(dict, Dialect::American);
        log(&format!("native: linter built in {:?}", start.elapsed()));
        Mutex::new(group)
    })
}

/// Lint kinds that are about spelling or taste, not grammar.
fn is_wanted(kind: &LintKind) -> bool {
    !matches!(
        kind,
        LintKind::Spelling
            | LintKind::Style
            | LintKind::Enhancement
            | LintKind::Readability
            | LintKind::Formatting
            | LintKind::Regionalism
            | LintKind::Redundancy
    )
}

pub fn check_text(text: &str) -> Vec<Finding> {
    let chars: Vec<char> = text.chars().collect();
    // utf16_at[i] is the UTF-16 offset of char i.
    let mut utf16_at = Vec::with_capacity(chars.len() + 1);
    let mut acc = 0usize;
    for c in &chars {
        utf16_at.push(acc);
        acc += c.len_utf16();
    }
    utf16_at.push(acc);

    let document = Document::new_curated(text, &PlainEnglish);
    let lints = {
        let mut guard = match linter().lock() {
            Ok(g) => g,
            Err(poisoned) => poisoned.into_inner(),
        };
        guard.lint(&document)
    };

    let mut out = Vec::new();
    for lint in lints {
        if !is_wanted(&lint.lint_kind) {
            continue;
        }
        let Some(suggestion) = lint.suggestions.first() else {
            continue;
        };
        let span = lint.span;
        if span.start >= span.end || span.end > chars.len() {
            continue;
        }
        let mut edited = chars.clone();
        suggestion.apply(span, &mut edited);
        let new_end = (span.end + edited.len()).saturating_sub(chars.len());
        if new_end < span.start || new_end > edited.len() {
            continue;
        }
        let replacement: String = edited[span.start..new_end].iter().collect();
        out.push(Finding {
            start: utf16_at[span.start],
            length: utf16_at[span.end] - utf16_at[span.start],
            replacement,
        });
    }
    out
}

#[cfg(target_os = "android")]
mod android {
    use super::*;
    use jni::objects::{JClass, JString};
    use jni::sys::{jobjectArray, jsize};
    use jni::JNIEnv;

    fn empty_array(env: &mut JNIEnv) -> jobjectArray {
        match env.new_object_array(0, "java/lang/String", JString::default()) {
            Ok(a) => a.into_raw(),
            Err(_) => std::ptr::null_mut(),
        }
    }

    /// `String[] check(String text)`: triples of start, length, replacement.
    #[no_mangle]
    pub extern "system" fn Java_org_futo_inputmethod_latin_spellcheck_HarperNative_check(
        mut env: JNIEnv,
        _class: JClass,
        text: JString,
    ) -> jobjectArray {
        let Ok(text) = env.get_string(&text) else {
            return empty_array(&mut env);
        };
        let text: String = text.into();
        let findings = catch_unwind(AssertUnwindSafe(|| check_text(&text))).unwrap_or_default();
        let Ok(array) = env.new_object_array(
            (findings.len() * 3) as jsize,
            "java/lang/String",
            JString::default(),
        ) else {
            return std::ptr::null_mut();
        };
        for (i, f) in findings.iter().enumerate() {
            for (j, value) in [f.start.to_string(), f.length.to_string(), f.replacement.clone()]
                .iter()
                .enumerate()
            {
                if let Ok(s) = env.new_string(value) {
                    let _ = env.set_object_array_element(&array, (i * 3 + j) as jsize, s);
                }
            }
        }
        array.into_raw()
    }

    /// Builds the checker ahead of the first real request.
    #[no_mangle]
    pub extern "system" fn Java_org_futo_inputmethod_latin_spellcheck_HarperNative_warmUp(
        _env: JNIEnv,
        _class: JClass,
    ) {
        // A throwaway check also initialises Harper's lazily built word lists.
        let _ = catch_unwind(|| {
            let _ = check_text("This is a test.");
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Instant;

    fn fixes(text: &str) -> Vec<(String, String)> {
        let u: Vec<u16> = text.encode_utf16().collect();
        check_text(text)
            .into_iter()
            .map(|f| (String::from_utf16_lossy(&u[f.start..f.start + f.length]), f.replacement))
            .collect()
    }

    #[test]
    fn finds_basic_mistakes() {
        let t0 = Instant::now();
        let first = fixes("This is an test.");
        println!("first call (builds checker): {:?}", t0.elapsed());
        println!("{first:?}");
        assert!(!first.is_empty());
        for s in [
            "I went to the the store, and its a nice day",
            "They could of won, i think. He don't know. We was late.",
            "Their going to be better then us. Give me a apple and an banana.",
            "Your welcome, there own car is broken.",
            "I'm sure there is an hour left, a university, an FBI agent. That that is fine.",
        ] {
            let t = Instant::now();
            let r = fixes(s);
            println!("{:?} -> {r:?}", t.elapsed());
        }
    }

    #[test]
    fn candidates() {
        for s in [
            "She walk to the store every day.",
            "He are late.",
            "I has a dog.",
            "They is here.",
            "Me and him went home.",
            "I seen it yesterday.",
            "This is a example of it.",
            "We should of gone home.",
            "I can't hardly wait.",
            "Alot of people came.",
            "He go to school.",
            "I would like to alot more time.",
        ] {
            println!("{s} -> {:?}", fixes(s));
        }
    }

    #[test]
    fn utf16_offsets_with_emoji() {
        let text = "Hi \u{1F600}\u{1F600} this is an test.";
        let u: Vec<u16> = text.encode_utf16().collect();
        for f in check_text(text) {
            println!("{:?}", String::from_utf16_lossy(&u[f.start..f.start + f.length]));
        }
    }
}
