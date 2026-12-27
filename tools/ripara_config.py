import glob, json, os, re, shutil, subprocess, sys, time

BASE = r"C:\Plancia_ADB"
SERVER = os.path.join(BASE, "adb_mcp.py")
REPORT = os.path.join(BASE, "logs", "diagnosi.log")
righe = []

def log(*a):
    t = " ".join(str(x) for x in a)
    print(t)
    righe.append(t)

def pulisci(t):
    return re.sub(r"[A-Za-z0-9_\-+/=]{40,}", "[omesso]", t)[:300]

def claude_aperto():
    if os.name != "nt":
        return False
    out = subprocess.run(["tasklist", "/FI", "IMAGENAME eq claude.exe", "/NH"],
                         capture_output=True, text=True, errors="replace").stdout
    return "claude.exe" in out.lower()

SALTA = {"cache", "code cache", "gpucache", "blob_storage", "vm_bundles", "claude-code", "claude-code-vm",
         "node_modules", "indexeddb", "service worker", "sentry", "crashpad", "local-agent-mode-sessions"}

def radici():
    loc = os.environ.get("LOCALAPPDATA", "")
    app = os.environ.get("APPDATA", "")
    pk = os.path.join(loc, "Packages", "*Claude*", "LocalCache")
    c = glob.glob(os.path.join(pk, "Roaming", "Claude*")) + glob.glob(os.path.join(pk, "Local", "Claude*"))
    c += glob.glob(os.path.join(app, "Claude*")) + glob.glob(os.path.join(loc, "Claude*"))
    return [d for d in c if os.path.isdir(d) and not d.lower().endswith("-3p")]

def esplora(d, livello=0):
    try:
        voci = os.listdir(d)
    except OSError:
        return
    yield d, voci
    if livello < 3:
        for v in voci:
            p = os.path.join(d, v)
            if v.lower() not in SALTA and os.path.isdir(p) and not os.path.islink(p):
                yield from esplora(p, livello + 1)

def cartelle():
    trovate = []
    for r in radici():
        nome = os.path.basename(r).lower()
        for d, voci in esplora(r):
            dati_app = "claude_desktop_config.json" in voci
            if nome.startswith("claude-data") and ("Local State" in voci or "Preferences" in voci):
                dati_app = True
            if d == r and (nome.startswith("claude-data") or nome == "claude"):
                dati_app = True
            if dati_app and d not in trovate:
                trovate.append(d)
    return trovate

def elenco():
    for r in radici():
        log("CONTENUTO", r, "->", ", ".join(sorted(os.listdir(r))[:40]))

def leggi(p):
    with open(p, encoding="utf-8-sig", errors="replace") as f:
        t = f.read()
    return json.loads(t) if t.strip() else {}

def stato_config(d):
    p = os.path.join(d, "claude_desktop_config.json")
    if not os.path.isfile(p):
        return
    log("CONFIG", p)
    log("  modificato:", time.ctime(os.path.getmtime(p)))
    log("  copie di riparazione:", len(glob.glob(p + ".bak-*")))
    try:
        srv = leggi(p).get("mcpServers")
    except Exception as e:
        log("  JSON non valido:", e)
        return
    if srv is None:
        log("  mcpServers: ASSENTE")
        return
    for nome, v in srv.items():
        cmd = v.get("command", "")
        log("  server:", nome, "| comando:", cmd, "| esiste:", bool(os.path.isfile(cmd) or shutil.which(cmd)))

def ripara(d):
    p = os.path.join(d, "claude_desktop_config.json")
    nuovo = not os.path.isfile(p)
    dati = {} if nuovo else leggi(p)
    log("  prima:", p, "| mcpServers:", "file assente" if nuovo else list(dati.get("mcpServers", {})) or "ASSENTE")
    if not nuovo:
        shutil.copy2(p, p + ".bak-" + time.strftime("%Y%m%d_%H%M%S"))
    dati.setdefault("mcpServers", {})["adb-plancia"] = {
        "command": sys.executable, "args": [SERVER], "env": {"ADB_WORKSPACE": BASE}}
    with open(p + ".tmp", "w", encoding="utf-8", newline="\n") as f:
        json.dump(dati, f, indent=2, ensure_ascii=False)
    os.replace(p + ".tmp", p)
    log("CREATO" if nuovo else "RIPARATO", p)
    return True

def prova_server():
    msg = [{"jsonrpc": "2.0", "id": 1, "method": "initialize",
            "params": {"protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "diag", "version": "1"}}},
           {"jsonrpc": "2.0", "method": "notifications/initialized"},
           {"jsonrpc": "2.0", "id": 2, "method": "tools/list"}]
    try:
        r = subprocess.run([sys.executable, SERVER], input="".join(json.dumps(m) + "\n" for m in msg),
                           capture_output=True, text=True, encoding="utf-8", errors="replace",
                           timeout=30, env=dict(os.environ, ADB_WORKSPACE=BASE))
        n = 0
        for riga in r.stdout.splitlines():
            try:
                n = max(n, len(json.loads(riga).get("result", {}).get("tools", [])))
            except Exception:
                pass
        log("SERVER: strumenti esposti =", n, "| codice uscita =", r.returncode)
        if not n:
            log("  errore:", pulisci(r.stderr[-600:]))
    except Exception as e:
        log("SERVER: non avviabile:", e)

def registri(d):
    for p in glob.glob(os.path.join(d, "logs", "*.log")):
        nome = os.path.basename(p).lower()
        log("  log presente:", nome)
        if not (nome.startswith("mcp") or nome == "main.log"):
            continue
        with open(p, encoding="utf-8", errors="replace") as f:
            f.seek(max(0, os.path.getsize(p) - 2_000_000))
            trovate = [r.rstrip() for r in f if re.search(r"adb-plancia|mcpServers|claude_desktop_config|Claude-Data|userData|MCP server", r, re.I)]
        if trovate:
            log("REGISTRO", p, "| modificato:", time.ctime(os.path.getmtime(p)))
            for r in trovate[-15:]:
                log("  ", pulisci(r))

def main():
    aperto = claude_aperto()
    log("Data:", time.ctime(), "| Claude aperto:", aperto, "| Python:", sys.executable)
    log("File server presente:", os.path.isfile(SERVER))
    dirs = cartelle()
    log("Cartelle dati Claude:", len(dirs))
    for d in dirs:
        log("  ", d)
    elenco()
    if not aperto and os.path.isfile(SERVER):
        for d in dirs:
            try:
                ripara(d)
            except Exception as e:
                log("RIPARAZIONE FALLITA", d, e)
    else:
        log("Solo diagnosi: nessuna modifica.")
    for d in dirs:
        stato_config(d)
    if os.path.isfile(SERVER):
        prova_server()
    viste = dirs + [r for r in radici() if r not in dirs]
    for d in viste:
        try:
            registri(d)
        except Exception as e:
            log("registri illeggibili", d, e)
    with open(REPORT, "a", encoding="utf-8") as f:
        f.write("\n".join(righe) + "\n\n")
    print("\nRapporto scritto in", REPORT)

if __name__ == "__main__":
    main()
