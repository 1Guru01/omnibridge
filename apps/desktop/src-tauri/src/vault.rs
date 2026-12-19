//! The TLS key and the hash of the phone credential stay in the current Windows user's DPAPI scope.
use serde::{Deserialize, Serialize};
use std::{fs, io::ErrorKind, net::Ipv4Addr, path::Path, ptr, slice};
use windows_sys::Win32::{
    Foundation::LocalFree,
    Security::Cryptography::{
        CRYPT_INTEGER_BLOB, CRYPTPROTECT_UI_FORBIDDEN, CryptProtectData, CryptUnprotectData,
    },
};

#[derive(Serialize, Deserialize)]
pub struct Identity {
    pub address: Ipv4Addr,
    #[serde(default)]
    pub interface: Option<String>,
    #[serde(default)]
    pub service_host: Option<String>,
    pub cert: Vec<u8>,
    pub key: Vec<u8>,
    pub verifier: Option<[u8; 32]>,
}

const ERROR: &str =
    "Could not access the protected pairing. Check Windows account and folder access.";
type Result<T> = std::result::Result<T, &'static str>;

fn dpapi(mut bytes: Vec<u8>, encrypt: bool) -> Result<Vec<u8>> {
    let input = CRYPT_INTEGER_BLOB {
        cbData: bytes.len().try_into().map_err(|_| ERROR)?,
        pbData: bytes.as_mut_ptr(),
    };
    let mut output = CRYPT_INTEGER_BLOB::default();
    // SAFETY: input points to the live Vec for this synchronous call. DPAPI owns the
    // output allocation until we copy its reported length and release it with LocalFree.
    unsafe {
        let ok = if encrypt {
            CryptProtectData(
                &input,
                ptr::null(),
                ptr::null(),
                ptr::null(),
                ptr::null(),
                CRYPTPROTECT_UI_FORBIDDEN,
                &mut output,
            )
        } else {
            CryptUnprotectData(
                &input,
                ptr::null_mut(),
                ptr::null(),
                ptr::null(),
                ptr::null(),
                CRYPTPROTECT_UI_FORBIDDEN,
                &mut output,
            )
        };
        if ok == 0 || output.pbData.is_null() {
            return Err(ERROR);
        }
        let data = slice::from_raw_parts(output.pbData, output.cbData as usize).to_vec();
        LocalFree(output.pbData.cast());
        Ok(data)
    }
}

pub fn load(file: &Path) -> Result<Option<Identity>> {
    let data = match fs::read(file) {
        Ok(data) => data,
        Err(e) if e.kind() == ErrorKind::NotFound => return Ok(None),
        Err(_) => return Err(ERROR),
    };
    let identity: Identity = serde_json::from_slice(&dpapi(data, false)?).map_err(|_| ERROR)?;
    identity.verifier.ok_or(ERROR)?;
    Ok(Some(identity))
}

pub fn save(file: &Path, identity: &Identity) -> Result<()> {
    let encrypted = dpapi(serde_json::to_vec(identity).map_err(|_| ERROR)?, true)?;
    fs::create_dir_all(file.parent().ok_or(ERROR)?).map_err(|_| ERROR)?;
    let temp = file.with_extension("tmp");
    fs::write(&temp, encrypted).map_err(|_| ERROR)?;
    fs::rename(temp, file).map_err(|_| ERROR)
}

pub fn remove(file: &Path) -> Result<()> {
    match fs::remove_file(file) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == ErrorKind::NotFound => Ok(()),
        Err(_) => Err(ERROR),
    }
}
