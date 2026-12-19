import { useEffect, useState } from "react";
import { invoke, isTauri } from "@tauri-apps/api/core";
import { save } from "@tauri-apps/plugin-dialog";

const charge = {
  charging: "Charging", full: "Full", discharging: "On battery",
  idle: "Not charging", unknown: "State unknown",
};
type Phone = { name: string; percent: number | null; charge: keyof typeof charge };
type Connection = {
  canManage: boolean;
  address: string | null;
  paired: boolean;
  phone: Phone | null;
  issue: string | null;
  code: string | null;
  seconds: number;
  transfer: FileTransfer | null;
};
type FileTransfer = { id: string; name: string; size: number; status: string };
type Matrix = { size: number; pixels: string };

export function reading(phone: Phone) {
  return phone.percent === null ? "Battery unavailable" : phone.percent + "% · " + charge[phone.charge];
}

export function useConnection(open: boolean) {
  const [link, setLink] = useState<Connection>();
  useEffect(() => {
    if (!isTauri()) return;
    let active = true;
    let timer: number;
    async function sync() {
      const snapshot = await invoke<Connection>("connection").catch(() => undefined);
      if (!active) return;
      setLink(snapshot);
      timer = window.setTimeout(sync, open ? 500 : 1500);
    }
    void sync();
    return () => {
      active = false;
      window.clearTimeout(timer);
    };
  }, [open]);
  return link;
}

function Qr({ size, pixels }: Matrix) {
  const path = Array.from(pixels, (pixel, i) => pixel === "1"
    ? "M" + (i % size) + " " + Math.floor(i / size) + "h1v1h-1z" : "").join("");
  return (
    <svg className="qr" role="img" aria-label="Single-use pairing QR code"
      viewBox={[-4, -4, size + 8, size + 8].join(" ")} shapeRendering="crispEdges">
      <path fill="black" d={path}/>
    </svg>
  );
}

function fileSize(bytes: number) {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

export function Pairing({ link, close }: { link?: Connection; close: () => void }) {
  const [addresses, setAddresses] = useState<string[]>([]);
  const [address, setAddress] = useState("");
  const [qr, setQr] = useState<Matrix>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [confirm, setConfirm] = useState(false);
  useEffect(() => {
    void invoke<string[]>("local_addresses").then(setAddresses)
      .catch(() => setError("Open the Windows app to pair."));
    return () => { void invoke("cancel_pairing").catch(() => {}); };
  }, []);

  async function act(command: string) {
    setBusy(true);
    setError("");
    try {
      if (command === "start_pairing") {
        setQr(await invoke<Matrix>(command, { address }));
      } else {
        await invoke(command, command === "approve_phone" ? { code: link?.code } : {});
        setQr(undefined);
        close();
      }
    } catch (reason) {
      setError(typeof reason === "string" ? reason : "Connection unavailable. Try again.");
    } finally {
      setBusy(false);
    }
  }

  async function decideTransfer(accept: boolean) {
    if (!link?.transfer) return;
    setBusy(true);
    setError("");
    try {
      const destination = accept
        ? await save({ title: "Save file from Android", defaultPath: link.transfer.name })
        : null;
      if (accept && destination === null) return;
      await invoke("decide_file_transfer", { transferId: link.transfer.id, destination });
    } catch (reason) {
      setError(typeof reason === "string" ? reason : "Could not respond to this file request.");
    } finally {
      setBusy(false);
    }
  }

  const reset = link?.issue && !link.address;
  if (link && !link.canManage) return <p role="alert">{link.issue}</p>;
  return (
    <div className="pair">
      {link?.issue && <p role="alert" className="error">{link.issue}</p>}
      {link?.paired || reset ? <>
        {link.paired && <p>{link.phone ? link.phone.name + " · " + reading(link.phone) :
          "Paired. Waiting for the phone to reconnect."}</p>}
        {link.transfer && <section className="transfer-card" aria-live="polite">
          <strong>{link.transfer.status === "waitingApproval" ? "Incoming file request" : "File transfer"}</strong>
          <p>{link.transfer.name} · {fileSize(link.transfer.size)}</p>
          {link.transfer.status === "waitingApproval" ? <div className="buttons">
            <button className="secondary" disabled={busy} onClick={() => void decideTransfer(false)}>Decline</button>
            <button className="primary" disabled={busy} onClick={() => void decideTransfer(true)}>
              Choose location · Approve
            </button>
          </div> : <small>{({
            receiving: "Receiving over encrypted Wi-Fi…",
            complete: "Saved and verified.",
            declined: "Request declined.",
            expired: "Request expired.",
            failed: "Transfer failed. Choose the file and try again.",
          } as Record<string, string>)[link.transfer.status] ?? "Transfer is being prepared."}</small>}
        </section>}
        <p>Revoking removes this PC’s pairing, stops status sharing and requires a new QR code.</p>
        <div className="buttons">
          <button className="secondary" onClick={close}>Close</button>
          <button className="primary" disabled={busy} onClick={() => confirm ? void act("revoke_phone") : setConfirm(true)}>
            {confirm ? "Confirm revocation" : "Revoke pairing"}
          </button>
        </div>
      </> : link?.address ? <>
        {link.code ? <>
          <p>Approve only if both screens show the same six digits. This allows device names, battery and charging status to sync.</p>
          <strong className="compare">{link.code}</strong>
        </> : qr ? <>
          <p>Scan with OmniBridge on Android. Keep this code private.</p>
          <Qr {...qr}/>
        </> : <p>Close this invitation and generate a new code.</p>}
        <small>Expires in {link.seconds}s · {link.address}</small>
        <div className="buttons">
          <button className="secondary" onClick={close}>Cancel</button>
          {link.code && <button className="primary" disabled={busy} onClick={() => void act("approve_phone")}>Codes match · Approve</button>}
        </div>
      </> : <>
        <p>Connect both devices to the same trusted Wi-Fi. Choose this PC’s private address to share names and phone battery status.</p>
        <label htmlFor="address">Windows network address</label>
        <select id="address" value={address} onChange={event => setAddress(event.target.value)}>
          <option value="">Choose an address</option>
          {addresses.map(ip => <option key={ip} value={ip}>
            {ip === "127.0.0.1" ? "Android emulator · This PC only" : ip}
          </option>)}
        </select>
        <button className="primary" disabled={!link || !address || busy} onClick={() => void act("start_pairing")}>
          {qr ? "Generate new QR code" : "Show QR code"}
        </button>
      </>}
      {error && <p role="alert" className="error">{error}</p>}
    </div>
  );
}
