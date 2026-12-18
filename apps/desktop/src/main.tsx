import { useEffect, useRef, useState } from "react";
import { createRoot } from "react-dom/client";
import { invoke, isTauri } from "@tauri-apps/api/core";
import { getCurrentWebviewWindow } from "@tauri-apps/api/webviewWindow";
import { Icon } from "./icons";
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
  pairing: "Pairing your phone",
  privacy: "Local only",
  settings: "Settings",
};

function App() {
  const [status, setStatus] = useState<DeviceStatus>();
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(true);
  const [panel, setPanel] = useState<Panel | null>(null);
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
        <section className="hero">
          <img className="scene" src="/devices.svg" alt=""/>
          <div className="copy">
            <h2>{named ? "Your PC is set up" : "Set up this PC"}</h2>
            <p>{named ? "Your display name is saved on this PC. See how secure Android pairing will work." : "Choose a name you’ll recognize when you pair your Android phone."}</p>
            <button className="primary" disabled={!named && (!isTauri() || busy)} onClick={() => open(named ? "pairing" : "name")}>
              {named ? "Pairing guide" : "Name this PC"} <Icon name="arrow" size={18}/>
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
            <button className="row" aria-label="Android pairing guide" onClick={() => open("pairing")}>
              <span className="tile phone"><Icon name="phone" size={24}/></span>
              <span className="details">
                <strong>Android phone</strong>
                <small>Pairing isn’t available in this build</small>
              </span>
              <span className="badge">Not paired</span>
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
            <small id="name-help">Use 1–32 characters. Stored only on this PC.</small>
            {saveError && <p role="alert" className="error">{saveError}</p>}
            <div className="buttons">
              <button type="button" className="secondary" onClick={() => dialog.current?.close()}>Cancel</button>
              <button type="submit" className="primary" disabled={busy || nameInvalid}>Save name</button>
            </div>
          </form>
        )}
        {panel === "pairing" && (
          <>
            <p>Phone pairing is planned for a future build. You can set up this PC now.</p>
            <ol>
              <li>Name this PC in OmniBridge.</li>
              <li>When pairing is available, connect both devices to the same private Wi-Fi network.</li>
              <li>Scan the QR code with OmniBridge on Android and approve the phone on this PC.</li>
            </ol>
            {!named && isTauri() && <button className="primary" onClick={() => open("name")}>Name this PC <Icon name="arrow" size={16}/></button>}
          </>
        )}
        {panel === "privacy" && (
          <>
            <p>Your display name and appearance preferences stay on this PC.</p>
            <p>This build has no account, cloud sync or phone connection. It doesn’t scan your network or read your phone.</p>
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
