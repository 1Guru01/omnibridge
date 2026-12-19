import { useEffect, useRef, useState } from "react";
import { createRoot } from "react-dom/client";
import { invoke, isTauri } from "@tauri-apps/api/core";
import { getCurrentWebviewWindow } from "@tauri-apps/api/webviewWindow";
import { Icon } from "./icons";
import { Pairing, reading, useConnection } from "./Pairing";
import "./styles.css";

type DeviceStatus = {
  displayName: string | null;
  platform: string;
  architecture: string;
  version: string;
};

type Panel = "name" | "pairing" | "privacy" | "settings";
const notices = { refreshed: "Status refreshed", saved: "PC name saved" };
const titles: Record<Panel, string> = {
  name: "Name this PC",
  pairing: "Android connection",
  privacy: "Local only",
  settings: "Settings",
};

function App() {
  const [status, setStatus] = useState<DeviceStatus>();
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(true);
  const [panel, setPanel] = useState<Panel | null>(null);
  const link = useConnection(panel === "pairing");
  const phone = link?.phone;
  const [draft, setDraft] = useState("");
  const [saveError, setSaveError] = useState("");
  const [notice, setNotice] = useState<keyof typeof notices | null>(null);
  const [theme, setTheme] = useState(() => localStorage.getItem("theme") || "system");
  const dialog = useRef<HTMLDialogElement>(null);
  const nameInput = useRef<HTMLInputElement>(null);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    document.documentElement.dataset.theme = theme;
  }, [theme]);

  useEffect(() => {
    if (!notice) return;
    const timer = window.setTimeout(() => setNotice(null), 2600);
    return () => window.clearTimeout(timer);
  }, [notice]);

  useEffect(() => {
    let active = true;
    let refreshing = attempt > 0;
    let unsubscribe: (() => void) | undefined;
    let timer: number | undefined;
    async function subscribe() {
      if (!isTauri()) {
        setError("Open OmniBridge with npm start to access this PC's settings.");
        setBusy(false);
        return;
      }
      try {
        const stop = await getCurrentWebviewWindow().listen<DeviceStatus>("device-status", ({ payload }) => {
          if (!active) return;
          window.clearTimeout(timer);
          setStatus(payload);
          setError("");
          setBusy(false);
          if (refreshing) {
            setNotice("refreshed");
            refreshing = false;
          }
        });
        if (!active) return stop();
        unsubscribe = stop;
        timer = window.setTimeout(() => {
          setBusy(false);
          setError("No response from the desktop app. Refresh to try again.");
        }, 5000);
        await invoke("refresh_status");
      } catch (reason) {
        if (!active) return;
        window.clearTimeout(timer);
        setError(unsubscribe && typeof reason === "string" ? reason : "Could not connect to the desktop app. Refresh to try again.");
        setBusy(false);
      }
    }
    void subscribe();
    return () => {
      active = false;
      window.clearTimeout(timer);
      unsubscribe?.();
    };
  }, [attempt]);

  function open(next: Panel) {
    setSaveError("");
    setDraft(status?.displayName ?? "");
    setPanel(next);
  }

  useEffect(() => {
    if (panel) {
      dialog.current?.showModal();
      if (panel === "name") nameInput.current?.select();
    }
  }, [panel]);

  async function save() {
    setBusy(true);
    setSaveError("");
    try {
      await invoke("save_display_name", { name: draft });
      dialog.current?.close();
      setNotice("saved");
    } catch (reason) {
      setSaveError(typeof reason === "string" ? reason : "Could not save this name. Please try again.");
    } finally {
      setBusy(false);
    }
  }

  const named = !!status?.displayName;
  const ready = !!status && !error;
  const nameInvalid = !draft.trim() || Array.from(draft.trim()).length > 32;

  return (
    <>
      <header>
        <div className="wrap top">
          <div className="brand"><img src="/mark.svg" alt="" width="36" height="36"/>OmniBridge</div>
          <div className="actions">
            <button className="privacy" onClick={() => open("privacy")}><Icon name="shield" size={17}/> Local only</button>
            <span className="divider" />
            <button className="icon" aria-label="Settings" title="Settings" onClick={() => open("settings")}><Icon name="settings" size={21}/></button>
          </div>
        </div>
      </header>
      <main className="wrap">
        <div className="heading">
          <h1>Devices</h1>
          <button className="secondary" disabled={busy} onClick={() => {
            setBusy(true);
            setNotice(null);
            setAttempt(attempt + 1);
          }}><Icon name={notice === "refreshed" ? "check" : "refresh"} size={16}/>{busy ? "Checking…" : "Refresh"}</button>
        </div>
        {error && <p className="error banner" role="alert">{error}</p>}
        {link?.transfer?.status === "waitingApproval" && panel !== "pairing" &&
          <button className="incoming-file" onClick={() => open("pairing")}>
            Incoming file from Android · Review and choose where to save it <Icon name="chevron" size={17}/>
          </button>}
        <section className="hero">
          <img className="scene" src="/devices.svg" alt=""/>
          <div className="copy">
            <h2>{phone ? "Phone connected" : link?.paired ? "Waiting for phone" : named ? "Connect your phone" : "Set up this PC"}</h2>
            <p>{link?.issue || (phone ? reading(phone) : link?.paired ? "Open OmniBridge on your phone on the same Wi-Fi. It will reconnect automatically." : named ? "Scan a QR code to see your Android battery and charging status over encrypted local Wi-Fi." : "Choose a name you’ll recognize when you pair your Android phone.")}</p>
            <button className="primary" disabled={!isTauri() || busy} onClick={() => open(named || link?.paired || link?.issue ? "pairing" : "name")}>
              {link?.paired || link?.issue ? "Manage connection" : named ? "Pair phone" : "Name this PC"} <Icon name="arrow" size={18}/>
            </button>
          </div>
        </section>
        <section aria-labelledby="status-title">
          <h2 id="status-title">Device status</h2>
          <div className="list">
            <button className="row" aria-label="Edit PC name" disabled={!isTauri() || busy} onClick={() => open("name")}>
              <span className="tile"><Icon name="monitor" size={24}/></span>
              <span className="details">
                <strong>{status?.displayName ?? "This PC"}</strong>
                <small>{status ? status.platform + " · " + status.architecture : "Windows desktop"}</small>
              </span>
              <span className={ready ? "badge ready" : "badge"}>{error ? "Unavailable" : ready ? "Ready" : "Checking"}</span>
              <Icon name="edit" size={18}/>
            </button>
            <button className="row" disabled={!isTauri()} onClick={() => open("pairing")}>
              <span className="tile phone"><Icon name="phone" size={24}/></span>
              <span className="details">
                <strong>{phone?.name ?? "Android phone"}</strong>
                <small>{phone ? reading(phone) : link?.paired ? "Waiting for a fresh reading" : "Pair with a QR code"}</small>
              </span>
              <span className={phone ? "badge ready" : "badge"}>{phone ? "Connected" : link?.paired ? "Offline" : "Not paired"}</span>
              <Icon name="chevron" size={18}/>
            </button>
          </div>
        </section>
        <footer aria-live="polite">
          {notice ? <><Icon name="check" size={16}/>{notices[notice]}</> : ready && <>OmniBridge {status.version}</>}
        </footer>
      </main>
      <dialog ref={dialog} aria-labelledby="dialog-title" onClose={() => setPanel(null)}>
        <div className="dialog-title">
          <h2 id="dialog-title">{panel && titles[panel]}</h2>
          <button className="icon" aria-label="Close" onClick={() => dialog.current?.close()}><Icon name="close"/></button>
        </div>
        {panel === "name" && (
          <form onSubmit={event => { event.preventDefault(); void save(); }}>
            <p>Choose a display name for OmniBridge. Your Windows computer name stays the same.</p>
            <label htmlFor="name">PC name</label>
            <input id="name" ref={nameInput} placeholder="e.g. Home laptop" value={draft} autoComplete="off"
              aria-describedby="name-help" onChange={event => { setDraft(event.target.value); setSaveError(""); }}/>
            <small id="name-help">Use 1–32 characters. Visible to your paired phone.</small>
            {saveError && <p role="alert" className="error">{saveError}</p>}
            <div className="buttons">
              <button type="button" className="secondary" onClick={() => dialog.current?.close()}>Cancel</button>
              <button type="submit" className="primary" disabled={busy || nameInvalid}>Save name</button>
            </div>
          </form>
        )}
        {panel === "pairing" && <Pairing link={link} close={() => dialog.current?.close()}/>}
        {panel === "privacy" && (
          <>
            <p>After you approve a phone, OmniBridge shares device status over encrypted local Wi-Fi. A file is sent only when you choose it on Android and approve the request on Windows.</p>
            <p>Windows protects your pairing. Revoke it from the Android device row to stop sharing and remove access.</p>
          </>
        )}
        {panel === "settings" && (
          <>
            <label htmlFor="theme">Appearance</label>
            <select id="theme" value={theme} onChange={event => {
              localStorage.setItem("theme", event.target.value);
              setTheme(event.target.value);
            }}>
              <option value="system">Use system setting</option>
              <option value="light">Light</option>
              <option value="dark">Dark</option>
            </select>
            <p>OmniBridge {status?.version}</p>
            <small>Beyond device boundaries.</small>
          </>
        )}
      </dialog>
    </>
  );
}

createRoot(document.getElementById("root")!).render(<App />);
