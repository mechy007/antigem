#![forbid(unsafe_code)]

//! Shared primitives for AntiGem's portable domain layer.

use serde::{Deserialize, Serialize};
use std::fmt;

/// Milliseconds since the Unix epoch, supplied by the platform adapter.
pub type TimestampMillis = u64;

/// A bounded, non-empty identifier used across project, task, agent and artifact records.
///
/// IDs are validated both when constructed directly and when deserialized from persisted data.
#[derive(Clone, Debug, Eq, Hash, PartialEq, Serialize, Deserialize)]
#[serde(try_from = "String", into = "String")]
pub struct StableId(String);

impl StableId {
    pub const MAX_BYTES: usize = 128;

    pub fn new(value: impl Into<String>) -> Result<Self, IdError> {
        let value = value.into();
        if value.trim().is_empty() {
            return Err(IdError::Empty);
        }
        if value.len() > Self::MAX_BYTES {
            return Err(IdError::TooLong);
        }
        if value.chars().any(char::is_control) {
            return Err(IdError::ControlCharacter);
        }
        if value.trim() != value {
            return Err(IdError::SurroundingWhitespace);
        }
        Ok(Self(value))
    }

    pub fn as_str(&self) -> &str {
        &self.0
    }
}

impl TryFrom<String> for StableId {
    type Error = IdError;

    fn try_from(value: String) -> Result<Self, Self::Error> {
        Self::new(value)
    }
}

impl From<StableId> for String {
    fn from(value: StableId) -> Self {
        value.0
    }
}

impl fmt::Display for StableId {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum IdError {
    Empty,
    TooLong,
    ControlCharacter,
    SurroundingWhitespace,
}

impl fmt::Display for IdError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Empty => f.write_str("identifier must not be empty"),
            Self::TooLong => f.write_str("identifier exceeds 128 UTF-8 bytes"),
            Self::ControlCharacter => f.write_str("identifier contains a control character"),
            Self::SurroundingWhitespace => f.write_str("identifier has surrounding whitespace"),
        }
    }
}

impl std::error::Error for IdError {}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn accepts_valid_identifiers() {
        let id = StableId::new("project-17").expect("valid identifier");
        assert_eq!(id.as_str(), "project-17");
        assert_eq!(id.to_string(), "project-17");
    }

    #[test]
    fn rejects_empty_and_unsafe_identifiers() {
        assert_eq!(StableId::new("  "), Err(IdError::Empty));
        assert_eq!(
            StableId::new(" leading"),
            Err(IdError::SurroundingWhitespace)
        );
        assert_eq!(StableId::new("line\nbreak"), Err(IdError::ControlCharacter));
        assert_eq!(StableId::new("x".repeat(129)), Err(IdError::TooLong));
    }
}
