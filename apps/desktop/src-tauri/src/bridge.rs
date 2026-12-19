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
pub const FILE_APPROVAL_TTL: Duration = Duration::from_secs(120);
const FILE_UPLOAD_TTL: Duration = Duration::from_secs(600);
pub const MAX_FILE_BYTES: u64 = 50 * 1024 * 1024;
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
    transfer: Option<FileTransfer>,
    pending_transfer: Option<PendingFileTransfer>,
    upload_grant: Option<StoredUploadGrant>,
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
    transfer: Option<FileTransfer>,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FileTransfer {
    id: String,
    name: String,
    size: u64,
    status: &'static str,
}

struct PendingFileTransfer {
    view: FileTransfer,
    sha256: [u8; 32],
    session: u64,
    decision: oneshot::Sender<Option<String>>,
}

pub struct UploadGrant {
    pub id: String,
    pub session: u64,
    pub size: u64,
    pub sha256: [u8; 32],
    pub destination: PathBuf,
}

struct StoredUploadGrant {
    token_hash: [u8; 32],
    expires: Instant,
    grant: UploadGrant,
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

fn parse_sha256(value: &str) -> Option<[u8; 32]> {
    if value.len() != 64 || !value.bytes().all(|byte| byte.is_ascii_hexdigit()) {
        return None;
    }
    let mut digest = [0; 32];
    for (index, pair) in value.as_bytes().chunks_exact(2).enumerate() {
        let byte = |value: u8| match value {
            b'0'..=b'9' => value - b'0',
            b'a'..=b'f' => value - b'a' + 10,
            b'A'..=b'F' => value - b'A' + 10,
            _ => unreachable!("validated hexadecimal input"),
        };
        digest[index] = byte(pair[0]) << 4 | byte(pair[1]);
    }
    Some(digest)
}

fn transfer_id() -> Result<String> {
    let bytes = random()?;
    Ok(bytes[..16]
        .iter()
        .map(|byte| format!("{byte:02x}"))
        .collect())
}

fn valid_file_name(name: &str) -> bool {
    !name.is_empty()
        && name.len() <= 255
        && name != "."
        && name != ".."
        && !name
            .chars()
            .any(|character| character.is_control() || matches!(character, '/' | '\\' | ':'))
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
        mut identity: Identity,
        invitation: Option<[u8; 32]>,
    ) -> Result<()> {
        // Pairing records written before DNS-SD did not store an adapter name. If the
        // original address is still visible, persist the matching name as a safe migration.
        let missing_interface = identity.interface.is_none();
        let missing_service_host =
            identity.service_host.is_none() && !identity.address.is_loopback();
        if missing_interface && let Some(name) = transport::interface_name(identity.address) {
            identity.interface = Some(name);
        }
        if missing_service_host {
            identity.service_host = Some(transport::service_host_from_certificate(&identity.cert));
        }
        let tls = transport::tls(&identity)?;
        if (missing_interface && identity.interface.is_some() || missing_service_host)
            && identity.verifier.is_some()
        {
            let _ = vault::save(&state.file, &identity);
        }
        let address = identity.address;
        let certificate = identity.cert.clone();
        let interface = identity.interface.clone();
        let service_host = identity.service_host.clone();
        let (stop, stopped) = watch::channel(());
        state.generation += 1;
        let generation = state.generation;
        let expires = Instant::now() + TTL;
        state.server = Some(Server {
            identity,
            invitation,
            expires,
            pending: None,
            transfer: None,
            pending_transfer: None,
            upload_grant: None,
            _stop: stop,
        });
        state.issue = None;
        tauri::async_runtime::spawn(transport::serve(
            self.clone(),
            generation,
            address,
            interface,
            service_host,
            certificate,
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

    pub fn offer_transfer(
        &self,
        generation: u64,
        session: u64,
        name: String,
        size: u64,
        sha256: &str,
    ) -> Option<(String, oneshot::Receiver<Option<String>>)> {
        if !valid_file_name(&name) || size > MAX_FILE_BYTES {
            return None;
        }
        let sha256 = parse_sha256(sha256)?;
        let id = transfer_id().ok()?;
        let mut state = self.lock();
        if state.generation != generation || state.session != session {
            return None;
        }
        let server = state.server.as_mut()?;
        if server.pending_transfer.is_some() || server.upload_grant.is_some() {
            return None;
        }
        let view = FileTransfer {
            id: id.clone(),
            name,
            size,
            status: "waitingApproval",
        };
        let (decision, receiver) = oneshot::channel();
        server.transfer = Some(view.clone());
        server.pending_transfer = Some(PendingFileTransfer {
            view,
            sha256,
            session,
            decision,
        });
        Some((id, receiver))
    }

    pub fn decide_transfer(&self, id: &str, destination: Option<PathBuf>) -> Result<()> {
        let mut state = self.lock();
        if state.owner.is_none() {
            return Err("Pairing is managed in another window.");
        }
        let current_session = state.session;
        let server = state
            .server
            .as_mut()
            .ok_or("No file transfer is waiting for approval.")?;
        let pending = server
            .pending_transfer
            .as_ref()
            .filter(|pending| pending.view.id == id && pending.session == current_session)
            .ok_or("This file request expired. Ask the phone to send it again.")?;
        if let Some(path) = &destination {
            if !path.is_absolute()
                || path.file_name().is_none()
                || !path.parent().is_some_and(|parent| parent.is_dir())
            {
                return Err("Choose a save location on this PC.");
            }
            let token = STANDARD.encode(random()?);
            server.upload_grant = Some(StoredUploadGrant {
                token_hash: hash(&token),
                expires: Instant::now() + FILE_UPLOAD_TTL,
                grant: UploadGrant {
                    id: pending.view.id.clone(),
                    session: pending.session,
                    size: pending.view.size,
                    sha256: pending.sha256,
                    destination: path.clone(),
                },
            });
            server.transfer = Some(FileTransfer {
                status: "receiving",
                ..pending.view.clone()
            });
            let pending = server
                .pending_transfer
                .take()
                .ok_or("File request expired.")?;
            if pending.decision.send(Some(token)).is_err() {
                server.upload_grant = None;
                if let Some(transfer) = server.transfer.as_mut() {
                    transfer.status = "failed";
                }
                return Err("The phone disconnected before the transfer started.");
            }
        } else {
            let pending = server
                .pending_transfer
                .take()
                .ok_or("File request expired.")?;
            server.transfer = Some(FileTransfer {
                status: "declined",
                ..pending.view.clone()
            });
            let _ = pending.decision.send(None);
        }
        Ok(())
    }

    pub fn claim_upload(&self, generation: u64, token: &str) -> Option<UploadGrant> {
        let mut state = self.lock();
        if state.generation != generation {
            return None;
        }
        let current_session = state.session;
        let server = state.server.as_mut()?;
        let stored = server.upload_grant.as_ref()?;
        if Instant::now() >= stored.expires
            || current_session != stored.grant.session
            || !bool::from(stored.token_hash.ct_eq(&hash(token)))
        {
            return None;
        }
        server.upload_grant.take().map(|stored| stored.grant)
    }

    pub fn finish_transfer(&self, generation: u64, id: &str, success: bool) {
        let mut state = self.lock();
        if state.generation != generation {
            return;
        }
        let Some(server) = state.server.as_mut() else {
            return;
        };
        if let Some(transfer) = server
            .transfer
            .as_mut()
            .filter(|transfer| transfer.id == id)
        {
            transfer.status = if success { "complete" } else { "failed" };
        }
    }

    pub fn expire_transfer(&self, generation: u64, id: &str) {
        let mut state = self.lock();
        if state.generation != generation {
            return;
        }
        let Some(server) = state.server.as_mut() else {
            return;
        };
        if server
            .pending_transfer
            .as_ref()
            .is_some_and(|pending| pending.view.id == id)
        {
            if let Some(pending) = server.pending_transfer.take() {
                let _ = pending.decision.send(None);
                server.transfer = Some(FileTransfer {
                    status: "expired",
                    ..pending.view
                });
            }
        }
    }

    pub fn disconnected(&self, session: u64) {
        let mut state = self.lock();
        if state.session == session {
            state.phone = None;
            if let Some(server) = state.server.as_mut() {
                if let Some(pending) = server.pending_transfer.take() {
                    let _ = pending.decision.send(None);
                }
                if server.upload_grant.take().is_some()
                    && let Some(transfer) = server.transfer.as_mut()
                {
                    transfer.status = "failed";
                }
            }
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
    let service_host = if address.is_loopback() {
        None
    } else {
        let bytes = random()?;
        let suffix: String = bytes[..12]
            .iter()
            .map(|byte| format!("{byte:02x}"))
            .collect();
        Some(format!("omnibridge-{suffix}.local"))
    };
    let host = service_host.clone().unwrap_or_else(|| "10.0.2.2".into());
    let generated = rcgen::generate_simple_self_signed(vec![host.clone()])
        .map_err(|_| "Could not generate a TLS identity.")?;
    let identity = Identity {
        address,
        interface: transport::interface_name(address),
        service_host,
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
        transfer: server.and_then(|s| s.transfer.clone()),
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
pub fn decide_file_transfer(
    bridge: tauri::State<'_, Bridge>,
    transfer_id: String,
    destination: Option<PathBuf>,
) -> Result<()> {
    bridge.decide_transfer(&transfer_id, destination)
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
