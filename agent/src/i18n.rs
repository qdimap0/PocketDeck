//! Tray / window language: Russian when the Windows UI language is Russian, English otherwise.
//! Use `tr!("русский", "English")` for every user-visible string.

use std::sync::OnceLock;

static RU: OnceLock<bool> = OnceLock::new();

pub fn ru() -> bool {
    *RU.get_or_init(|| {
        let lang = unsafe { windows_sys::Win32::Globalization::GetUserDefaultUILanguage() };
        (lang & 0x3FF) == 0x19 // LANG_RUSSIAN
    })
}

#[macro_export]
macro_rules! tr {
    ($ru:expr, $en:expr $(,)?) => {
        if $crate::i18n::ru() { $ru } else { $en }
    };
}
