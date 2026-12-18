use serde::Serialize;
use std::{fs, io::ErrorKind, path::Path};

pub const READ_ERROR: &str =
    "Could not read the saved PC name. Check folder permissions or save a new name.";
pub const SAVE_ERROR: &str = "Could not save the PC name. Check folder permissions and try again.";
const NAME_FILE: &str = "display-name.txt";

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceStatus {
    display_name: Option<String>,
    platform: &'static str,
    architecture: &'static str,
    version: &'static str,
}

impl DeviceStatus {
    pub fn local(display_name: Option<String>) -> Self {
        Self {
            display_name,
            platform: if cfg!(windows) {
                "Windows"
            } else {
                std::env::consts::OS
            },
            architecture: match std::env::consts::ARCH {
                "x86_64" => "x64",
                "aarch64" => "ARM64",
                arch => arch,
            },
            version: env!("CARGO_PKG_VERSION"),
        }
    }
}

pub fn validate(name: &str) -> Result<&str, &'static str> {
    if name.chars().any(char::is_control) {
        return Err("Use a single line without control characters.");
    }
    let trimmed = name.trim();
    if trimmed.is_empty() || trimmed.chars().count() > 32 {
        return Err("Enter a name between 1 and 32 characters.");
    }
    Ok(trimmed)
}

pub fn load(dir: &Path) -> Result<Option<String>, &'static str> {
    match fs::read_to_string(dir.join(NAME_FILE)) {
        Ok(name) => validate(&name)
            .map(|name| Some(name.to_owned()))
            .map_err(|_| READ_ERROR),
        Err(error) if error.kind() == ErrorKind::NotFound => Ok(None),
        Err(_) => Err(READ_ERROR),
    }
}

pub fn save(dir: &Path, name: &str) -> Result<String, &'static str> {
    let name = validate(name)?;
    fs::create_dir_all(dir).map_err(|_| SAVE_ERROR)?;
    // Write alongside the existing file so a failed write preserves the previous name.
    let temp = dir.join(format!("display-name-{}.tmp", std::process::id()));
    fs::write(&temp, name).map_err(|_| SAVE_ERROR)?;
    fs::rename(temp, dir.join(NAME_FILE)).map_err(|_| SAVE_ERROR)?;
    Ok(name.to_owned())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_display_names() {
        assert_eq!(validate("  Home PC  "), Ok("Home PC"));
        assert!(validate("   ").is_err());
        assert!(validate("a\nb").is_err());
        assert!(validate(&"a".repeat(33)).is_err());
        assert!(validate(&"電".repeat(32)).is_ok());
    }

    #[test]
    fn missing_name_and_updates_round_trip() {
        let dir = std::env::temp_dir().join(format!("omnibridge-test-{}", std::process::id()));
        fs::create_dir(&dir).unwrap();
        assert_eq!(load(&dir), Ok(None));
        save(&dir, "Desk").unwrap();
        save(&dir, "  Laptop  ").unwrap();
        assert!(save(&dir, "  ").is_err());
        assert_eq!(load(&dir).unwrap().as_deref(), Some("Laptop"));
        fs::remove_file(dir.join(NAME_FILE)).unwrap();
        fs::remove_dir(dir).unwrap();
    }
}
