use crate::{
    bridge::{Bridge, Reading},
    vault::Identity,
};
use axum::{
    Router,
    extract::ws::{Message, WebSocket, WebSocketUpgrade},
    routing::get,
};
use hyper::server::conn::http1;
use hyper_util::{rt::TokioIo, service::TowerToHyperService};
use serde::Deserialize;
use serde_json::json;
use std::{
    net::{IpAddr, Ipv4Addr},
    sync::Arc,
    time::{Duration, Instant},
};
use tokio::{
    net::TcpListener,
    sync::{Semaphore, watch},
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
    tls: TlsAcceptor,
    mut stop: watch::Receiver<()>,
) {
    let slots = Arc::new(Semaphore::new(8));
    let mut last = None;
    loop {
        let mask = addresses()
            .into_iter()
            .find(|(ip, _)| *ip == address)
            .map(|(_, m)| m);
        let bound = if address.is_private() || address == Ipv4Addr::LOCALHOST {
            TcpListener::bind((address, 8765)).await.ok().zip(mask)
        } else {
            None
        };
        let Some((listener, mask)) = bound else {
            bridge.listener_status(generation, Some("Waiting for the saved address and TCP port 8765. Check Wi-Fi or close another OmniBridge window."));
            tokio::select! {
                _ = stop.changed() => return,
                _ = sleep(Duration::from_secs(4)) => continue,
            }
        };
        bridge.listener_status(generation, None);
        loop {
            let accepted = tokio::select! {
                _ = stop.changed() => return,
                result = listener.accept() => result,
            };
            let Ok((stream, addr)) = accepted else { break };
            if !allowed(address, mask, addr.ip())
                || last.is_some_and(|t: Instant| t.elapsed() < Duration::from_millis(100))
            {
                continue;
            }
            last = Some(Instant::now());
            let Ok(slot) = slots.clone().try_acquire_owned() else {
                continue;
            };
            let acceptor = tls.clone();
            let app = bridge.clone();
            let mut stopped = stop.clone();
            tokio::spawn(async move {
                let connection = async {
                    let Ok(stream) = acceptor.accept(stream).await else {
                        return;
                    };
                    let slot = Arc::new(slot);
                    let router = Router::new().route(
                        "/v1/status",
                        get(move |upgrade: WebSocketUpgrade| async move {
                            upgrade
                                .max_frame_size(2048)
                                .max_message_size(2048)
                                .on_upgrade(move |mut socket| async move {
                                    let _slot = slot;
                                    tokio::select! {
                                        biased;
                                        _ = stopped.changed() => {
                                            // Expiry, cancellation or revocation. A normal process exit
                                            // drops TCP without this message and remains retryable.
                                            send(&mut socket, json!({"type":"denied"})).await;
                                        },
                                        _ = session(&mut socket, app, generation) => {},
                                    }
                                })
                        }),
                    );
                    let _ = http1::Builder::new()
                        .keep_alive(false)
                        .max_buf_size(8192)
                        .serve_connection(TokioIo::new(stream), TowerToHyperService::new(router))
                        .with_upgrades()
                        .await;
                };
                let _ = timeout(Duration::from_secs(8), connection).await;
            });
        }
        sleep(Duration::from_secs(1)).await;
    }
}

#[derive(Deserialize)]
#[serde(tag = "type", rename_all = "lowercase", deny_unknown_fields)]
enum Input {
    Pair { token: String },
    Auth { credential: String },
    Status { data: Reading },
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
        while let Some(Input::Status { data }) = read(ws, 35).await {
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
        Some(())
    }
    .await;
    bridge.disconnected(session);
    result
}
