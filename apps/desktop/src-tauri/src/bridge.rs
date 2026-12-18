use crate::{
    device, transport,
    vault::{self, Identity},
};
use base64::{Engine, engine::general_purpose::STANDARD};
use qrcode::{Color, QrCode};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::{
    net::Ipv4Addr,
    path::PathBuf,
    sync::{Arc, Mutex, MutexGuard},
    time::{Duration, Instant},
};
use subtle::ConstantTimeEq;
use tokio::sync::{oneshot, watch};

const TTL: Duration = Duration::from_secs(120);
const EXPIRED: &str = "Invitation closed. Generate a new code.";
type Result<T> = std::result::Result<T, &'static str>;

#[derive(Clone)]
pub struct Bridge(Arc<Mutex<Inner>>);

struct Inner {
    // Prevent another app instance from restoring a stale key after revocation.
    owner: Option<std::fs::File>,
    file: PathBuf,
    config: PathBuf,
    generation: u64,
    server: Option<Server>,
    issue: Option<&'static str>,
    session: u64,
    phone: Option<Reading>,
}

struct Server {
    identity: Identity,
    expires: Instant,
    invitation: Option<[u8; 32]>,
    pending: Option<Pending>,
    // Dropping the final sender closes both the listener and all upgraded sockets.
    _stop: watch::Sender<()>,
}

struct Pending {
    code: String,
    approval: oneshot::Sender<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Snapshot {
    can_manage: bool,
    paired: bool,
    address: Option<Ipv4Addr>,
    seconds: u64,
    code: Option<String>,
    issue: Option<&'static str>,
    phone: Option<Reading>,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Reading {
    name: String,
    percent: Option<u8>,
    charge: Charge,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
enum Charge {
    Charging,
    Full,
    Discharging,
    Idle,
    Unknown,
}

#[derive(Serialize)]
pub struct Matrix {
    size: usize,
    pixels: String,
}

fn random() -> Result<[u8; 32]> {
    let mut bytes = [0; 32];
    getrandom::fill(&mut bytes).map_err(|_| "Secure random generation failed.")?;
    Ok(bytes)
}

fn hash(value: &str) -> [u8; 32] {
    Sha256::digest(value.as_bytes()).into()
}

impl Bridge {
    pub fn load(dir: PathBuf, config: PathBuf) -> Self {
        let file = dir.join("pairing-v1.dpapi");
        let owner = std::fs::create_dir_all(&dir)
            .ok()
            .and_then(|_| {
                std::fs::File::options()
                    .read(true)
                    .write(true)
                    .create(true)
                    .truncate(false)
                    .open(dir.join("pairing.lock"))
                    .ok()
            })
            .filter(|file| file.try_lock().is_ok());
        let saved = if owner.is_some() {
            vault::load(&file)
        } else {
            Err("Pairing unavailable. Close other OmniBridge windows and reopen this app.")
        };
        let bridge = Self(Arc::new(Mutex::new(Inner {
            owner,
            file,
            config,
            generation: 0,
            server: None,
            issue: None,
            session: 0,
            phone: None,
        })));
        let mut inner = bridge.lock();
        match saved {
            Ok(Some(id)) => {
                if let Err(e) = bridge.start(&mut inner, id, None) {
                    inner.issue = Some(e);
                }
            }
            Err(e) => inner.issue = Some(e),
            _ => {}
        }
        drop(inner);
        bridge
    }

    fn lock(&self) -> MutexGuard<'_, Inner> {
        self.0.lock().expect("bridge state unavailable")
    }

    fn start(
        &self,
        state: &mut Inner,
        identity: Identity,
        invitation: Option<[u8; 32]>,
    ) -> Result<()> {
        let tls = transport::tls(&identity)?;
        let address = identity.address;
        let (stop, stopped) = watch::channel(());
        state.generation += 1;
        let generation = state.generation;
        let expires = Instant::now() + TTL;
        state.server = Some(Server {
            identity,
            invitation,
            expires,
            pending: None,
            _stop: stop,
        });
        state.issue = None;
        tauri::async_runtime::spawn(transport::serve(
            self.clone(),
            generation,
            address,
            tls,
            stopped,
        ));
        if invitation.is_some() {
            let bridge = self.clone();
            tauri::async_runtime::spawn(async move {
                tokio::time::sleep_until(expires.into()).await;
                bridge.cancel(generation);
            });
        }
        Ok(())
    }

    pub fn cancel(&self, generation: u64) {
        let mut state = self.lock();
        if state.generation == generation
            && state
                .server
                .as_ref()
                .is_some_and(|s| s.identity.verifier.is_none())
        {
            state.reset();
        }
    }

    pub fn listener_status(&self, generation: u64, issue: Option<&'static str>) {
        let mut state = self.lock();
        if state.generation == generation {
            state.issue = issue;
        }
    }

    // A valid token is consumed under the same lock that creates the approval request.
    pub fn claim(
        &self,
        generation: u64,
        token: &str,
    ) -> Option<(String, oneshot::Receiver<String>)> {
        let mut state = self.lock();
        let server = state.current(generation)?;
        let expected = server.invitation?;
        if Instant::now() >= server.expires || !bool::from(expected.ct_eq(&hash(token))) {
            return None;
        }
        let bytes = random().ok()?;
        let number = u32::from_be_bytes(bytes[..4].try_into().ok()?) % 1_000_000;
        let code = format!("{number:06}");
        let (approval, rx) = oneshot::channel();
        server.invitation = None;
        server.pending = Some(Pending {
            code: code.clone(),
            approval,
        });
        Some((code, rx))
    }

    pub fn authenticate(&self, generation: u64, credential: &str) -> Option<u64> {
        let mut state = self.lock();
        let expected = state.current(generation)?.identity.verifier?;
        if !bool::from(expected.ct_eq(&hash(credential))) {
            return None;
        }
        state.session += 1;
        state.phone = None;
        Some(state.session)
    }

    pub fn update(&self, session: u64, data: Reading) -> Option<String> {
        let mut state = self.lock();
        if state.session != session
            || data.percent.is_some_and(|p| p > 100)
            || device::validate(&data.name).ok()? != data.name
        {
            return None;
        }
        state.phone = Some(data);
        Some(
            device::load(&state.config)
                .ok()
                .flatten()
                .unwrap_or_else(|| "Windows PC".into()),
        )
    }

    pub fn disconnected(&self, session: u64) {
        let mut state = self.lock();
        if state.session == session {
            state.phone = None;
        }
    }
}

impl Inner {
    fn reset(&mut self) {
        self.generation += 1;
        self.session += 1;
        self.server = None;
        self.phone = None;
        self.issue = None;
    }

    fn current(&mut self, generation: u64) -> Option<&mut Server> {
        if self.generation != generation {
            return None;
        }
        self.server.as_mut()
    }
}

#[tauri::command]
pub fn local_addresses() -> Vec<Ipv4Addr> {
    transport::addresses()
        .into_iter()
        .map(|(ip, _)| ip)
        .collect()
}

#[tauri::command]
pub fn start_pairing(bridge: tauri::State<'_, Bridge>, address: Ipv4Addr) -> Result<Matrix> {
    if !local_addresses().contains(&address) {
        return Err("Choose an available private interface.");
    }
    let mut state = bridge.lock();
    if state.owner.is_none() || state.server.is_some() || state.issue.is_some() {
        return Err("Close or revoke the current connection first.");
    }
    // The stock Android emulator routes this single virtual address to host loopback.
    let host = if address.is_loopback() {
        "10.0.2.2".into()
    } else {
        address.to_string()
    };
    let generated = rcgen::generate_simple_self_signed(vec![host.clone()])
        .map_err(|_| "Could not generate a TLS identity.")?;
    let identity = Identity {
        address,
        cert: generated.cert.der().to_vec(),
        key: generated.signing_key.serialize_der(),
        verifier: None,
    };
    let token = STANDARD.encode(random()?);
    let payload = serde_json::json!({
        "v": 1, "host": host, "cert": STANDARD.encode(&identity.cert), "token": token
    });
    let qr = QrCode::new(payload.to_string()).map_err(|_| "Could not create QR code.")?;
    let matrix = Matrix {
        size: qr.width(),
        pixels: qr
            .to_colors()
            .iter()
            .map(|c| if *c == Color::Dark { '1' } else { '0' })
            .collect(),
    };
    bridge.start(&mut state, identity, Some(hash(&token)))?;
    Ok(matrix)
}

#[tauri::command]
pub fn connection(bridge: tauri::State<'_, Bridge>) -> Snapshot {
    let state = bridge.lock();
    let server = state.server.as_ref();
    let paired = server.is_some_and(|s| s.identity.verifier.is_some());
    Snapshot {
        can_manage: state.owner.is_some(),
        paired,
        address: server.map(|s| s.identity.address),
        seconds: server.filter(|_| !paired).map_or(0, |s| {
            s.expires
                .saturating_duration_since(Instant::now())
                .as_secs()
        }),
        code: server
            .and_then(|s| s.pending.as_ref())
            .map(|p| p.code.clone()),
        issue: state.issue,
        phone: state.phone.clone(),
    }
}

#[tauri::command]
pub fn approve_phone(bridge: tauri::State<'_, Bridge>, code: String) -> Result<()> {
    let mut state = bridge.lock();
    let file = state.file.clone();
    let server = state.server.as_mut().ok_or(EXPIRED)?;
    let pending = server.pending.as_ref().ok_or(EXPIRED)?;
    if pending.code != code || pending.approval.is_closed() || Instant::now() >= server.expires {
        return Err(EXPIRED);
    }
    let credential = STANDARD.encode(random()?);
    server.identity.verifier = Some(hash(&credential));
    if let Err(e) = vault::save(&file, &server.identity) {
        server.identity.verifier = None;
        return Err(e);
    }
    if server
        .pending
        .take()
        .ok_or(EXPIRED)?
        .approval
        .send(credential)
        .is_err()
    {
        vault::remove(&file)?;
        state.reset();
        return Err(EXPIRED);
    }
    Ok(())
}

#[tauri::command]
pub fn cancel_pairing(bridge: tauri::State<'_, Bridge>) {
    let generation = bridge.lock().generation;
    bridge.cancel(generation);
}

#[tauri::command]
pub fn revoke_phone(bridge: tauri::State<'_, Bridge>) -> Result<()> {
    let mut state = bridge.lock();
    if state.owner.is_none() {
        return Err("Pairing is managed in another window.");
    }
    vault::remove(&state.file)?;
    state.reset();
    Ok(())
}
