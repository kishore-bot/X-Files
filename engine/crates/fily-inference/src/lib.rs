#![forbid(unsafe_code)]

pub mod grammar;

#[cfg(all(target_os = "android", target_arch = "aarch64"))]
mod android;
#[cfg(all(target_os = "android", target_arch = "aarch64"))]
pub use android::FilyEngine;

/// Why a request failed. [FilyError::Backend] means that the engine itself failed.
#[derive(Debug)]
pub enum FilyError {
    Cancelled,
    Limit(String),
    Backend(String),
}

impl From<String> for FilyError {
    fn from(detail: String) -> Self {
        Self::Backend(detail)
    }
}

impl From<FilyError> for String {
    fn from(error: FilyError) -> Self {
        match error {
            FilyError::Cancelled => "Fily request cancelled".into(),
            FilyError::Limit(detail) | FilyError::Backend(detail) => detail,
        }
    }
}

pub struct Completion {
    pub text: String,
    pub tokens: u32,
    pub first_token_ms: u64,
    pub elapsed_ms: u64,
    /// Prompt tokens decoded for this request (the prefill cost).
    pub prefill_tokens: u32,
    /// Prompt tokens kept from the previous request instead of being read again.
    pub reused_tokens: u32,
    pub prefill_ms: u64,
}

#[cfg(not(all(target_os = "android", target_arch = "aarch64")))]
pub struct FilyEngine;

#[cfg(not(all(target_os = "android", target_arch = "aarch64")))]
impl FilyEngine {
    pub fn load(_: String, _: String) -> Result<Self, String> {
        Err("Fily inference is available in the Android arm64 app".into())
    }

    pub fn complete(&self, _: String, _: String, _: u32) -> Result<Completion, FilyError> {
        Err(FilyError::Backend("Fily inference requires the Android app".into()))
    }

    pub fn cancel(&self) {}
}
