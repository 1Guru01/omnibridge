use crate::{
    bridge::{Bridge, FILE_APPROVAL_TTL, Reading},
    vault::Identity,
};
use axum::{
    Router,
    body::Body,
    extract::ws::{Message, WebSocket, WebSocketUpgrade},
    http::{HeaderMap, StatusCode, header::AUTHORIZATION},
    routing::{get, post},
};
use futures_util::StreamExt;
use hyper::server::conn::http1;
use hyper_util::{rt::TokioIo, service::TowerToHyperService};
use mdns_sd::{IfKind, ServiceDaemon, ServiceInfo};
use serde::Deserialize;
use serde_json::json;
use sha2::{Digest, Sha256};
use std::{
    collections::{HashMap, HashSet},
    net::{IpAddr, Ipv4Addr},
    path::Path,
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};
use tokio::{
    fs::OpenOptions,
    io::AsyncWriteExt,
    net::TcpListener,
    sync::{Semaphore, mpsc, watch},
    task::JoinHandle,
    time::{sleep, timeout},
};
use tokio_rustls::{
    TlsAcceptor,
    rustls::{ServerConfig, pki_types::PrivatePkcs8KeyDer},
};

pub fn addresses() -> Vec<(Ipv4Addr, Ipv4Addr)> {
    let mut result = vec![(Ipv4Addr::LOCALHOST, Ipv4Addr::new(255, 255, 255, 255))];
    for interface in if_addrs::get_if_addrs().unwrap_or_default() {
        if let if_addrs::IfAddr::V4(v4) = interface.addr
            && v4.ip.is_private()
            && !v4.netmask.is_unspecified()
        {
            result.push((v4.ip, v4.netmask));
        }
    }
    result
}

pub fn interface_name(address: Ipv4Addr) -> Option<String> {
    if_addrs::get_if_addrs()
        .ok()?
        .into_iter()
        .find_map(|interface| {
            let if_addrs::IfAddr::V4(v4) = interface.addr else {
                return None;
            };
            (v4.ip == address).then_some(interface.name)
        })
}

pub fn service_host_from_certificate(certificate: &[u8]) -> String {
    format!(
        "omnibridge-{}.local",
        fingerprint(certificate).get(..24).unwrap_or_default()
    )
}

fn private_addresses(interface_name: Option<&str>) -> Vec<(Ipv4Addr, Ipv4Addr)> {
    let mut result = HashMap::new();
    for interface in if_addrs::get_if_addrs().unwrap_or_default() {
        if interface_name.is_some_and(|name| name != interface.name.as_str()) {
            continue;
        }
        if let if_addrs::IfAddr::V4(v4) = interface.addr
            && v4.ip.is_private()
            && !v4.netmask.is_unspecified()
        {
            result.insert(v4.ip, v4.netmask);
        }
    }
    result.into_iter().collect()
}

pub fn tls(id: &Identity) -> Result<TlsAcceptor, &'static str> {
    // The phone authenticates in the first WSS frame, after verifying the PC certificate.
    let provider = tokio_rustls::rustls::crypto::aws_lc_rs::default_provider();
    let config = ServerConfig::builder_with_provider(provider.into())
        .with_safe_default_protocol_versions()
        .map_err(|_| "Could not initialize TLS.")?
        .with_no_client_auth()
        .with_single_cert(
            vec![id.cert.clone().into()],
            PrivatePkcs8KeyDer::from(id.key.clone()).into(),
        )
        .map_err(|_| "Could not open the TLS identity. Revoke and pair again.")?;
    Ok(TlsAcceptor::from(Arc::new(config)))
}

fn allowed(local: Ipv4Addr, mask: Ipv4Addr, peer: IpAddr) -> bool {
    let IpAddr::V4(peer) = peer else { return false };
    if local == Ipv4Addr::LOCALHOST {
        return peer.is_loopback();
    }
    local.is_private() && peer.is_private() && local & mask == peer & mask
}

pub async fn serve(
    bridge: Bridge,
    generation: u64,
    address: Ipv4Addr,
    interface_name: Option<String>,
    service_host: Option<String>,
    certificate: Vec<u8>,
    tls: TlsAcceptor,
    mut stop: watch::Receiver<()>,
) {
    let slots = Arc::new(Semaphore::new(8));
    let last = Arc::new(Mutex::new(None));

    // The Android emulator reaches this PC through its special loopback alias.
    // Keep that path direct; physical private-network pairings use DNS-SD below.
    if address.is_loopback() {
        listen_on(
            bridge,
            generation,
            address,
            Ipv4Addr::new(255, 255, 255, 255),
            tls,
            stop,
            slots,
            last,
            None,
        )
        .await;
        return;
    }

    advertise_and_listen(
        bridge,
        generation,
        interface_name,
        service_host,
        certificate,
        tls,
        &mut stop,
        slots,
        last,
    )
    .await;
}

async fn advertise_and_listen(
    bridge: Bridge,
    generation: u64,
    interface_name: Option<String>,
    service_host: Option<String>,
    certificate: Vec<u8>,
    tls: TlsAcceptor,
    stop: &mut watch::Receiver<()>,
    slots: Arc<Semaphore>,
    last: Arc<Mutex<Option<Instant>>>,
) {
    let daemon = ServiceDaemon::new().ok();
    let fingerprint = fingerprint(&certificate);
    let instance = fingerprint
        .get(..24)
        .map(|value| format!("OmniBridge-{value}"));
    let host = service_host.map(|value| format!("{value}."));
    let fullname = instance
        .as_ref()
        .map(|value| format!("{value}._omnibridge._tcp.local."));
    let mut bound = HashSet::new();
    let mut published = HashSet::new();
    let mut listeners: HashMap<Ipv4Addr, (Ipv4Addr, JoinHandle<()>)> = HashMap::new();
    let (status_tx, mut status_rx) = mpsc::unbounded_channel();
    let mut refresh = tokio::time::interval(Duration::from_secs(2));
    let mut discovery_error = daemon.is_none();

    loop {
        tokio::select! {
            _ = stop.changed() => break,
            Some((ip, is_bound)) = status_rx.recv() => {
                if is_bound { bound.insert(ip); } else { bound.remove(&ip); }
            },
            _ = refresh.tick() => {}
        }

        let current = private_addresses(interface_name.as_deref());
        let current_by_ip: HashMap<_, _> = current.iter().copied().collect();
        bound.retain(|ip| current_by_ip.contains_key(ip));
        listeners.retain(|ip, (mask, task)| {
            if current_by_ip.get(ip) == Some(mask) {
                true
            } else {
                task.abort();
                bound.remove(ip);
                false
            }
        });
        for (ip, mask) in current {
            if !listeners.contains_key(&ip) {
                let task = tokio::spawn(listen_on(
                    bridge.clone(),
                    generation,
                    ip,
                    mask,
                    tls.clone(),
                    stop.clone(),
                    slots.clone(),
                    last.clone(),
                    Some(status_tx.clone()),
                ));
                listeners.insert(ip, (mask, task));
            }
        }

        if bound.is_empty() {
            bridge.listener_status(generation, Some(
                "Waiting for the selected private network and TCP port 8765. Check Wi-Fi or close another OmniBridge window."
            ));
        } else if discovery_error {
            bridge.listener_status(
                generation,
                Some("Status sharing is listening, but local network discovery could not start."),
            );
        } else {
            bridge.listener_status(generation, None);
        }

        if bound != published {
            // Re-registering the same DNS-SD instance does not reliably replace its
            // address records on every mDNS responder, so withdraw the old record first.
            if !published.is_empty() {
                if let (Some(daemon), Some(fullname)) = (&daemon, &fullname) {
                    let _ = daemon.unregister(fullname);
                }
                published.clear();
            }
            let addresses: Vec<_> = bound.iter().map(|ip| IpAddr::V4(*ip)).collect();
            if addresses.is_empty() {
                if let (Some(daemon), Some(fullname)) = (&daemon, &fullname) {
                    let _ = daemon.unregister(fullname);
                }
                published.clear();
            } else if let (Some(daemon), Some(instance), Some(host)) = (&daemon, &instance, &host) {
                let properties = [("fp", fingerprint.as_str()), ("v", "1")];
                let info = ServiceInfo::new(
                    "_omnibridge._tcp.local.",
                    instance,
                    host,
                    addresses.as_slice(),
                    8765,
                    &properties[..],
                );
                match info {
                    Ok(mut info) => {
                        let _ = info.set_host_ttl(10);
                        let _ = info.set_other_ttl(10);
                        if let Some(name) = &interface_name {
                            info.set_interfaces(vec![IfKind::Name(name.clone())]);
                        }
                        match daemon.register(info) {
                            Ok(()) => {
                                published = bound.clone();
                                discovery_error = false;
                            }
                            Err(_) => discovery_error = true,
                        }
                    }
                    Err(_) => discovery_error = true,
                }
            }
        }
    }

    for (_, (_, task)) in listeners {
        task.abort();
    }
    if let (Some(daemon), Some(fullname)) = (&daemon, &fullname) {
        let _ = daemon.unregister(fullname);
        let _ = daemon.shutdown();
    }
    bridge.listener_status(generation, None);
}

fn fingerprint(certificate: &[u8]) -> String {
    use sha2::{Digest, Sha256};
    use std::fmt::Write;
    let digest = Sha256::digest(certificate);
    let mut result = String::with_capacity(digest.len() * 2);
    for byte in digest {
        write!(&mut result, "{byte:02x}").expect("writing to a String cannot fail");
    }
    result
}

async fn listen_on(
    bridge: Bridge,
    generation: u64,
    address: Ipv4Addr,
    mask: Ipv4Addr,
    tls: TlsAcceptor,
    mut stop: watch::Receiver<()>,
    slots: Arc<Semaphore>,
    last: Arc<Mutex<Option<Instant>>>,
    status: Option<mpsc::UnboundedSender<(Ipv4Addr, bool)>>,
) {
    loop {
        let Ok(listener) = TcpListener::bind((address, 8765)).await else {
            if let Some(status) = &status {
                let _ = status.send((address, false));
            } else {
                bridge.listener_status(generation, Some(
                    "Waiting for the saved address and TCP port 8765. Check Wi-Fi or close another OmniBridge window."
                ));
            }
            tokio::select! {
                _ = stop.changed() => return,
                _ = sleep(Duration::from_secs(4)) => continue,
            }
        };
        if let Some(status) = &status {
            let _ = status.send((address, true));
        } else {
            bridge.listener_status(generation, None);
        }
        loop {
            let accepted = tokio::select! {
                _ = stop.changed() => return,
                result = listener.accept() => result,
            };
            let Ok((stream, peer)) = accepted else { break };
            if !allowed(address, mask, peer.ip()) {
                continue;
            }
            let recent = {
                let mut last = last.lock().expect("connection rate limiter unavailable");
                if last.is_some_and(|time| time.elapsed() < Duration::from_millis(100)) {
                    true
                } else {
                    *last = Some(Instant::now());
                    false
                }
            };
            if recent {
                continue;
            }
            let Ok(slot) = slots.clone().try_acquire_owned() else {
                continue;
            };
            let acceptor = tls.clone();
            let app = bridge.clone();
            let stopped = stop.clone();
            tokio::spawn(async move {
                let Ok(Ok(stream)) = timeout(Duration::from_secs(8), acceptor.accept(stream)).await
                else {
                    return;
                };
                let slot = Arc::new(slot);
                let websocket_app = app.clone();
                let upload_app = app;
                let router = Router::new()
                    .route(
                        "/v1/status",
                        get(move |upgrade: WebSocketUpgrade| {
                            let app = websocket_app.clone();
                            let slot = slot.clone();
                            let mut stopped = stopped.clone();
                            async move {
                                upgrade
                                    .max_frame_size(2048)
                                    .max_message_size(2048)
                                    .on_upgrade(move |mut socket| async move {
                                        let _slot = slot;
                                        tokio::select! {
                                            biased;
                                            _ = stopped.changed() => {
                                                send(&mut socket, json!({"type":"denied"})).await;
                                            },
                                            _ = session(&mut socket, app, generation) => {},
                                        }
                                    })
                            }
                        }),
                    )
                    .route(
                        "/v1/file",
                        post(move |headers: HeaderMap, body: Body| {
                            let app = upload_app.clone();
                            async move { upload(headers, body, app, generation).await }
                        }),
                    );
                let _ = http1::Builder::new()
                    .keep_alive(false)
                    .max_buf_size(8192)
                    .serve_connection(TokioIo::new(stream), TowerToHyperService::new(router))
                    .with_upgrades()
                    .await;
            });
        }
        if let Some(status) = &status {
            let _ = status.send((address, false));
        }
        tokio::select! {
            _ = stop.changed() => return,
            _ = sleep(Duration::from_secs(1)) => {}
        }
    }
}

fn temporary_path(destination: &Path, transfer_id: &str) -> Option<std::path::PathBuf> {
    let parent = destination.parent()?;
    let name = destination.file_name()?.to_string_lossy();
    Some(parent.join(format!(".{name}.omnibridge-{transfer_id}.partial")))
}

async fn upload(headers: HeaderMap, body: Body, bridge: Bridge, generation: u64) -> StatusCode {
    let Some(token) = headers
        .get(AUTHORIZATION)
        .and_then(|value| value.to_str().ok())
        .and_then(|value| value.strip_prefix("Bearer "))
    else {
        return StatusCode::UNAUTHORIZED;
    };
    let Some(grant) = bridge.claim_upload(generation, token) else {
        return StatusCode::UNAUTHORIZED;
    };
    let content_length = headers
        .get(axum::http::header::CONTENT_LENGTH)
        .and_then(|value| value.to_str().ok())
        .and_then(|value| value.parse::<u64>().ok());
    if content_length != Some(grant.size) {
        bridge.finish_transfer(generation, &grant.id, false);
        return StatusCode::BAD_REQUEST;
    }
    let Some(temp) = temporary_path(&grant.destination, &grant.id) else {
        bridge.finish_transfer(generation, &grant.id, false);
        return StatusCode::BAD_REQUEST;
    };
    let file = match OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&temp)
        .await
    {
        Ok(file) => file,
        Err(_) => {
            bridge.finish_transfer(generation, &grant.id, false);
            return StatusCode::INTERNAL_SERVER_ERROR;
        }
    };
    let result = timeout(Duration::from_secs(600), async {
        let mut file = file;
        let mut stream = body.into_data_stream();
        let mut received = 0u64;
        let mut digest = Sha256::new();
        while let Some(chunk) = stream.next().await {
            let chunk = chunk.map_err(|_| StatusCode::BAD_REQUEST)?;
            received = received
                .checked_add(chunk.len() as u64)
                .ok_or(StatusCode::PAYLOAD_TOO_LARGE)?;
            if received > grant.size || received > crate::bridge::MAX_FILE_BYTES {
                return Err(StatusCode::PAYLOAD_TOO_LARGE);
            }
            digest.update(&chunk);
            file.write_all(&chunk)
                .await
                .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?;
        }
        let digest: [u8; 32] = digest.finalize().into();
        if received != grant.size || digest != grant.sha256 {
            return Err(StatusCode::UNPROCESSABLE_ENTITY);
        }
        file.flush()
            .await
            .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?;
        file.sync_all()
            .await
            .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?;
        drop(file);
        Ok::<(), StatusCode>(())
    })
    .await;
    let status = match result {
        Ok(Ok(())) => match tokio::fs::rename(&temp, &grant.destination).await {
            Ok(()) => StatusCode::OK,
            Err(_) => StatusCode::INTERNAL_SERVER_ERROR,
        },
        Ok(Err(status)) => status,
        Err(_) => StatusCode::REQUEST_TIMEOUT,
    };
    if status != StatusCode::OK {
        let _ = tokio::fs::remove_file(&temp).await;
    }
    bridge.finish_transfer(generation, &grant.id, status == StatusCode::OK);
    status
}

#[derive(Deserialize)]
#[serde(tag = "type", rename_all = "snake_case", deny_unknown_fields)]
enum Input {
    Pair {
        token: String,
    },
    Auth {
        credential: String,
    },
    Status {
        data: Reading,
    },
    FileOffer {
        name: String,
        size: u64,
        sha256: String,
    },
}

async fn read(ws: &mut WebSocket, seconds: u64) -> Option<Input> {
    let Message::Text(body) = timeout(Duration::from_secs(seconds), ws.recv())
        .await
        .ok()??
        .ok()?
    else {
        return None;
    };
    serde_json::from_str(&body).ok()
}

async fn send(ws: &mut WebSocket, body: serde_json::Value) -> Option<()> {
    timeout(
        Duration::from_secs(5),
        ws.send(Message::Text(body.to_string().into())),
    )
    .await
    .ok()?
    .ok()
}

async fn wait_for_transfer_decision(
    ws: &mut WebSocket,
    bridge: &Bridge,
    session: u64,
    mut decision: tokio::sync::oneshot::Receiver<Option<String>>,
) -> Option<Option<String>> {
    let deadline = tokio::time::sleep(FILE_APPROVAL_TTL);
    tokio::pin!(deadline);
    let mut window = Instant::now();
    let mut count = 0;
    loop {
        tokio::select! {
            result = &mut decision => return Some(result.ok()?),
            _ = &mut deadline => return Some(None),
            incoming = ws.recv() => {
                match incoming?.ok()? {
                    Message::Text(body) => {
                        let Input::Status { data } = serde_json::from_str(&body).ok()? else {
                            return None;
                        };
                        if window.elapsed() >= Duration::from_secs(1) {
                            window = Instant::now();
                            count = 0;
                        }
                        count += 1;
                        if count > 10 {
                            return None;
                        }
                        let name = bridge.update(session, data)?;
                        send(ws, json!({"type":"ack", "name":name})).await?;
                    }
                    Message::Ping(data) => ws.send(Message::Pong(data)).await.ok()?,
                    Message::Pong(_) => {}
                    _ => return None,
                }
            }
        }
    }
}

async fn session(ws: &mut WebSocket, bridge: Bridge, generation: u64) -> Option<()> {
    let mut request = read(ws, 8).await?;
    if let Input::Pair { token } = request {
        let Some((code, approval)) = bridge.claim(generation, &token) else {
            return send(ws, json!({"type":"denied"})).await;
        };
        let result = async {
            send(ws, json!({"type":"compare", "code":code})).await?;
            let credential = tokio::select! {
                result = approval => result.ok()?,
                _ = ws.recv() => return None,
            };
            send(ws, json!({"type":"paired", "credential":credential})).await
        }
        .await;
        if result.is_none() {
            bridge.cancel(generation);
        }
        result?;
        request = read(ws, 15).await?;
    }
    let Input::Auth { credential } = request else {
        return None;
    };
    let Some(session) = bridge.authenticate(generation, &credential) else {
        return send(ws, json!({"type":"denied"})).await;
    };
    let result = async {
        send(ws, json!({"type":"ready"})).await?;
        let mut window = Instant::now();
        let mut count = 0;
        while let Some(request) = read(ws, 35).await {
            match request {
                Input::Status { data } => {
                    if window.elapsed() >= Duration::from_secs(1) {
                        window = Instant::now();
                        count = 0;
                    }
                    count += 1;
                    if count > 10 {
                        break;
                    }
                    let name = bridge.update(session, data)?;
                    send(ws, json!({"type":"ack","name":name})).await?;
                }
                Input::FileOffer { name, size, sha256 } => {
                    let Some((id, decision)) =
                        bridge.offer_transfer(generation, session, name, size, &sha256)
                    else {
                        send(ws, json!({"type":"file_rejected"})).await?;
                        continue;
                    };
                    send(ws, json!({"type":"file_offer_received", "id":id})).await?;
                    let approved =
                        wait_for_transfer_decision(ws, &bridge, session, decision).await?;
                    let Some(token) = approved else {
                        bridge.expire_transfer(generation, &id);
                        send(ws, json!({"type":"file_declined", "id":id})).await?;
                        continue;
                    };
                    send(
                        ws,
                        json!({"type":"file_authorized", "id":id, "token":token}),
                    )
                    .await?;
                }
                Input::Pair { .. } | Input::Auth { .. } => break,
            }
        }
        Some(())
    }
    .await;
    bridge.disconnected(session);
    result
}
