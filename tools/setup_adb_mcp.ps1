<#
  setup_adb_mcp.ps1 v2.0 - Installa/aggiorna e configura il server MCP "adb-plancia" per Claude Desktop.
  Windows 11 + Windows PowerShell 5.1. Script AUTOSUFFICIENTE e IDEMPOTENTE:
  contiene al suo interno il codice di adb_mcp.py (here-string a apici singoli).

  Cosa fa:
    1. Verifica/installa Python 3 e Android Platform-Tools (adb) via winget
    2. Crea C:\Plancia_ADB (o %ADB_WORKSPACE%) e scrive adb_mcp.py (UTF-8 senza BOM, con backup)
    3. Aggiunge la voce "adb-plancia" a claude_desktop_config.json (backup, JSON validato, altri server intatti)
    4. Verifica: py_compile, test JSON-RPC reale, config senza BOM, adb start-server
#>

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$script:ExitCode = 0

# ---------------------------------------------------------------------------
# Codice incorporato (NON modificare: i terminatori '@ devono stare a colonna 0)
# ---------------------------------------------------------------------------

$AdbMcpCode = @'
#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
adb-plancia - server MCP stdio (JSON-RPC 2.0) per ADB verso autoradio Android.

Solo libreria standard Python 3. Mai log su stdout (stdout = canale JSON-RPC).
Regola di sicurezza (v2):
  - letture e azioni reversibili: eseguite subito;
  - tutto il resto: finestra di console con descrizione e richiesta y/n;
  - operazioni a rischio blocco/brick: bisogna digitare CONFERMO.
Non esiste alcuna variabile d'ambiente che salti la conferma.

Variabili d'ambiente:
  ADB_WORKSPACE  cartella di lavoro per tutti i file locali (default C:\\Plancia_ADB)
"""

import base64
import datetime
import fnmatch
import glob
import ipaddress
import json
import os
import posixpath
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import time
import traceback

SERVER_NAME = "adb-plancia"
SERVER_VERSION = "2.0.0"
DEFAULT_PROTOCOL = "2024-11-05"
DEFAULT_WORKSPACE = "C:\\Plancia_ADB"
MAX_OUT = 12000
MAX_CMD_LEN = 4000
MAX_BATCH = 40
WAIT_CONFIRM_S = 40      # attesa per chiamata, sotto il timeout del client MCP
CONFIRM_EXPIRY_S = 3600  # oltre, la risposta viene scartata
APPROVED_RC = 42
MAX_IMAGE_BYTES = 2500000

_OUT = None  # canale JSON-RPC, assegnato in main()


def log(msg):
    try:
        sys.stderr.buffer.write((str(msg) + "\n").encode("utf-8", "replace"))
        sys.stderr.buffer.flush()
    except Exception:
        pass


class ToolError(Exception):
    """Errore di validazione/esecuzione di un tool (diventa isError=true)."""


class RpcError(Exception):
    """Errore di protocollo JSON-RPC."""

    def __init__(self, code, message):
        Exception.__init__(self, message)
        self.code = code
        self.message = message


# ---------------------------------------------------------------------------
# Utilita' generali
# ---------------------------------------------------------------------------

def workspace():
    return os.path.abspath(os.environ.get("ADB_WORKSPACE") or DEFAULT_WORKSPACE)


def decode(b):
    if b is None:
        return ""
    s = b.decode("utf-8", errors="replace")
    return s.replace("\r\n", "\n").replace("\r", "\n")


def truncate(text, limit=MAX_OUT, keep="head"):
    if len(text) <= limit:
        return text
    note = "[output troncato: %d caratteri totali, mostrati %d]" % (len(text), limit)
    if keep == "tail":
        return note + "\n..." + text[-limit:]
    return text[:limit] + "\n..." + note


def result(text, is_error=False, image_png=None):
    content = [{"type": "text", "text": text}]
    if image_png:
        content.append({
            "type": "image",
            "data": base64.b64encode(image_png).decode("ascii"),
            "mimeType": "image/png",
        })
    return {"content": content, "isError": bool(is_error)}


def find_adb():
    p = shutil.which("adb")
    if p:
        return p
    base = os.environ.get("LOCALAPPDATA")
    if base:
        pattern = os.path.join(base, "Microsoft", "WinGet", "Packages",
                               "Google.PlatformTools*", "platform-tools", "adb.exe")
        hits = sorted(glob.glob(pattern))
        if hits:
            return hits[-1]
    return None


def run_adb(args, timeout=30, serial=None):
    adb = find_adb()
    if not adb:
        raise ToolError("adb non trovato (PATH e %LOCALAPPDATA%\\Microsoft\\WinGet\\Packages\\"
                        "Google.PlatformTools*\\platform-tools). Installa Android Platform-Tools.")
    cmd = [adb]
    if serial:
        cmd += ["-s", serial]
    cmd += list(args)
    kw = {}
    if os.name == "nt":
        kw["creationflags"] = 0x08000000  # CREATE_NO_WINDOW
    try:
        cp = subprocess.run(cmd, shell=False, stdin=subprocess.DEVNULL,
                            capture_output=True, timeout=timeout, **kw)
    except subprocess.TimeoutExpired:
        raise ToolError("Timeout (%ds) eseguendo: adb %s" % (timeout, " ".join(args)[:200]))
    except OSError as e:
        raise ToolError("Impossibile eseguire adb: %s" % e)
    return cp.returncode, cp.stdout, cp.stderr


# ---------------------------------------------------------------------------
# Validazione argomenti generici
# ---------------------------------------------------------------------------

_SERIAL_RX = re.compile(r"^[A-Za-z0-9._:\[\]\-]{1,80}$")
_CTRL = re.compile(r"[\x00-\x08\x0a-\x1f\x7f]")  # tutti i controlli tranne TAB


def get_serial(a):
    s = a.get("serial")
    if s is None or s == "":
        return None
    if not isinstance(s, str) or not _SERIAL_RX.match(s):
        raise ToolError("serial non valido (ammessi: lettere, cifre, . _ : [ ] -)")
    return s


def get_str(a, name, required=True, maxlen=600):
    v = a.get(name)
    if v is None or v == "":
        if required:
            raise ToolError("parametro obbligatorio mancante: %s" % name)
        return None
    if not isinstance(v, str):
        raise ToolError("il parametro %s deve essere una stringa" % name)
    if len(v) > maxlen:
        raise ToolError("il parametro %s supera %d caratteri" % (name, maxlen))
    return v


def get_int(a, name, default, lo, hi):
    v = a.get(name)
    if v is None or v == "":
        return default
    if isinstance(v, bool):
        raise ToolError("%s deve essere un intero" % name)
    if isinstance(v, str) and re.match(r"^\d{1,9}$", v.strip()):
        v = int(v.strip())
    if isinstance(v, float) and v == int(v):
        v = int(v)
    if not isinstance(v, int):
        raise ToolError("%s deve essere un intero" % name)
    if v < lo or v > hi:
        raise ToolError("%s fuori intervallo (%d-%d)" % (name, lo, hi))
    return v


# ---------------------------------------------------------------------------
# Rete: solo IP privati LAN o loopback
# ---------------------------------------------------------------------------

_V4_OK = [ipaddress.ip_network(x) for x in
          ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "127.0.0.0/8")]
_V6_OK = [ipaddress.ip_network(x) for x in ("::1/128", "fc00::/7", "fe80::/10")]


def is_lan_or_loopback(ip):
    if ip.version == 6:
        mapped = ip.ipv4_mapped
        if mapped is not None:
            return is_lan_or_loopback(mapped)
        return any(ip in n for n in _V6_OK)
    return any(ip in n for n in _V4_OK)


def validate_connect(host, port):
    """Restituisce (target 'host:port' pronto per adb, ip, port)."""
    if not isinstance(host, str) or not host.strip():
        raise ToolError("host obbligatorio (indirizzo IP della radio)")
    h = host.strip()
    emb_port = None
    m = re.match(r"^\[([^\]]+)\](?::(\d+))?$", h)
    if m:
        h, emb_port = m.group(1), m.group(2)
    elif h.count(":") == 1:
        h, emb_port = h.split(":", 1)
    if port is None or port == "":
        port = emb_port if emb_port is not None else 5555
    if isinstance(port, bool):
        raise ToolError("porta non valida")
    if isinstance(port, str):
        if not re.match(r"^\d{1,5}$", port.strip()):
            raise ToolError("porta non valida")
        port = int(port.strip())
    if isinstance(port, float) and port == int(port):
        port = int(port)
    if not isinstance(port, int) or port < 1 or port > 65535:
        raise ToolError("porta fuori intervallo (1-65535)")
    if "%" in h:
        raise ToolError("zone-id IPv6 non supportato")
    try:
        ip = ipaddress.ip_address(h)
    except ValueError:
        raise ToolError("host non valido: serve un indirizzo IP (IPv4 o IPv6), non un nome host")
    if not is_lan_or_loopback(ip):
        raise ToolError("indirizzo %s bloccato: ammessi solo IP privati LAN (10/8, 172.16/12, "
                        "192.168/16, fc00::/7, fe80::/10) o loopback" % ip)
    if ip.version == 6:
        target = "[%s]:%d" % (ip.compressed, port)
    else:
        target = "%s:%d" % (ip.compressed, port)
    return target, ip, port


# ---------------------------------------------------------------------------
# Percorsi locali (confinati in ADB_WORKSPACE) e remoti (Android)
# ---------------------------------------------------------------------------

_WIN_RESERVED = set(["con", "prn", "aux", "nul"] +
                    ["com%d" % i for i in range(1, 10)] +
                    ["lpt%d" % i for i in range(1, 10)])


def _inside(path, root):
    a = os.path.normcase(os.path.abspath(path))
    b = os.path.normcase(os.path.abspath(root))
    try:
        return os.path.commonpath([a, b]) == b
    except ValueError:
        return False


def safe_local_path(name, must_exist=False):
    if not isinstance(name, str) or not name.strip():
        raise ToolError("percorso locale mancante o non valido")
    n = name.strip()
    if len(n) > 300:
        raise ToolError("percorso locale troppo lungo")
    if _CTRL.search(n) or "\t" in n:
        raise ToolError("caratteri di controllo nel percorso locale")
    if any(c in n for c in '<>"|?*'):
        raise ToolError("caratteri non ammessi nel percorso locale")
    parts = [p for p in re.split(r"[\\/]+", n) if p != ""]
    if any(p == ".." for p in parts):
        raise ToolError("path traversal (..) non ammesso")
    has_drive = bool(re.match(r"^[A-Za-z]:", n))
    rest = n[2:] if has_drive else n
    if ":" in rest:
        raise ToolError("':' non ammesso nel percorso (alternate data stream)")
    if has_drive and os.name != "nt":
        raise ToolError("drive Windows non ammesso su questo sistema")
    for p in parts:
        if has_drive and p == parts[0] and re.match(r"^[A-Za-z]:$", p):
            continue
        base = p.split(".")[0].strip().lower()
        if base in _WIN_RESERVED:
            raise ToolError("nome riservato Windows non ammesso: %s" % p)
        if p.endswith(" ") or p.endswith("."):
            raise ToolError("componente con spazio/punto finale non ammesso: %s" % p)
    ws = workspace()
    is_abs = has_drive or n.startswith("\\") or n.startswith("/") or os.path.isabs(n)
    cand = os.path.abspath(n) if is_abs else os.path.abspath(os.path.join(ws, n))
    real = os.path.realpath(cand)
    if not _inside(real, os.path.realpath(ws)):
        raise ToolError("percorso fuori da ADB_WORKSPACE (%s)" % ws)
    if must_exist and not os.path.isfile(real):
        raise ToolError("file locale inesistente dentro ADB_WORKSPACE: %s" % name)
    return cand


_REMOTE_RX = re.compile(r"^[A-Za-z0-9_.@+,=:~ \-/()\[\]]+$")
PULL_BLOCKED = ("/proc", "/sys", "/dev")
PUSH_ALLOWED = ("/sdcard", "/storage", "/data/local/tmp")


def _norm_remote(p):
    if not isinstance(p, str) or not p.strip():
        raise ToolError("percorso Android mancante")
    p = p.strip()
    if len(p) > 400:
        raise ToolError("percorso Android troppo lungo")
    if _CTRL.search(p) or "\t" in p:
        raise ToolError("caratteri di controllo nel percorso Android")
    if not p.startswith("/"):
        raise ToolError("il percorso Android deve essere assoluto (inizia con /)")
    if not _REMOTE_RX.match(p):
        raise ToolError("caratteri non ammessi nel percorso Android")
    if any(c == ".." for c in p.split("/")):
        raise ToolError("path traversal (..) non ammesso")
    n = posixpath.normpath(re.sub(r"/+", "/", p))
    return n


def _under(n, prefix):
    return n == prefix or n.startswith(prefix + "/")


def validate_pull_remote(p):
    n = _norm_remote(p)
    if n == "/":
        raise ToolError("pull della radice non ammesso")
    for b in PULL_BLOCKED:
        if _under(n, b):
            raise ToolError("percorso di sistema bloccato: %s" % b)
    return n


def validate_push_remote(p):
    n = _norm_remote(p)
    if not any(_under(n, a) for a in PUSH_ALLOWED):
        raise ToolError("push consentito solo sotto /sdcard/, /storage/ o /data/local/tmp/")
    return n


# ---------------------------------------------------------------------------
# Tokenizzazione shell (quote-aware) e validatori comandi
# ---------------------------------------------------------------------------

def split_pipeline(cmd, allow_pipe):
    """Divide in segmenti (liste di token) rispettando le virgolette.
    Rifiuta caratteri/operatori pericolosi ovunque e operatori non quotati."""
    if not isinstance(cmd, str):
        raise ToolError("command deve essere una stringa")
    if not cmd.strip():
        raise ToolError("comando vuoto")
    if len(cmd) > MAX_CMD_LEN:
        raise ToolError("comando troppo lungo (max %d)" % MAX_CMD_LEN)
    if _CTRL.search(cmd):
        raise ToolError("newline, CR, NUL e caratteri di controllo non ammessi")
    for ch in ("`", "$", ";", "<", ">", "\\"):
        if ch in cmd:
            raise ToolError("carattere non ammesso: %s" % ch)
    if "&&" in cmd or "||" in cmd:
        raise ToolError("concatenazioni && e || non ammesse")
    segments, tokens, cur = [], [], []
    have = False
    quote = None
    for ch in cmd:
        if quote:
            if ch == quote:
                quote = None
            else:
                cur.append(ch)
            continue
        if ch in ("'", '"'):
            quote = ch
            have = True
            continue
        if ch in (" ", "\t"):
            if have:
                tokens.append("".join(cur))
                cur, have = [], False
            continue
        if ch == "|":
            if not allow_pipe:
                raise ToolError("pipe non ammessa in questo tool")
            if have:
                tokens.append("".join(cur))
                cur, have = [], False
            if not tokens:
                raise ToolError("pipe senza comando")
            segments.append(tokens)
            tokens = []
            continue
        if ch in "&(){}":
            raise ToolError("operatore shell non quotato non ammesso: %s" % ch)
        cur.append(ch)
        have = True
    if quote:
        raise ToolError("virgolette non bilanciate")
    if have:
        tokens.append("".join(cur))
    if not tokens:
        raise ToolError("comando vuoto dopo la pipe")
    segments.append(tokens)
    return segments


def has_flag(tok, chars):
    return (len(tok) > 1 and tok[0] == "-" and tok[1] != "-"
            and any(c in tok[1:] for c in chars))


READ_CMDS = set("""cat ls stat getprop dumpsys ps top df du free uptime uname id whoami date ip
ifconfig netstat ss grep egrep fgrep head tail wc find readlink realpath md5sum sha256sum echo env
printenv logcat pm wm settings cmd service""".split())
PIPE_CMDS = set("grep egrep fgrep head tail wc sort uniq cut tr".split())
CONTENT_READERS = set("cat head tail grep egrep fgrep wc md5sum sha256sum".split())
FIND_BAD = set(["-exec", "-execdir", "-ok", "-okdir", "-delete"])
DUMPSYS_BAD = set(["set", "reset", "unplug", "force-idle", "unforce", "step", "enable", "disable",
                   "--reset", "--enable", "--disable", "--write", "--charged", "--clear",
                   "--commit", "--latency-clear"])
IP_OBJECTS = set("addr address a link l route r neigh n rule".split())
IP_READ_VERBS = set("show list ls get".split())
IP_FLAGS = set("-4 -6 -s -o -d -br -brief".split())
LOGCAT_BAD_SHORT = "crfGnPp"


def check_read_segment(t, first):
    cmd, args = t[0], t[1:]
    if first:
        if cmd not in READ_CMDS:
            raise ToolError("comando non in allowlist di sola lettura: %s" % cmd)
    else:
        if cmd not in PIPE_CMDS:
            raise ToolError("pipe consentita solo verso grep/egrep/fgrep/head/tail/wc/sort/uniq/"
                            "cut/tr (trovato: %s)" % cmd)
    if cmd in CONTENT_READERS:
        for a in args:
            if a.startswith("/dev/") or a == "/dev" or a.startswith("/proc/kmsg"):
                raise ToolError("lettura di device/stream infiniti non ammessa: %s" % a)
    if cmd == "tail":
        for a in args:
            if has_flag(a, "fF") or a.startswith("--follow"):
                raise ToolError("tail -f/-F non ammesso")
    elif cmd == "top":
        if not any(re.match(r"^-[A-Za-z]*n\d*$", a) for a in args):
            raise ToolError("top richiede -n <iterazioni> (es. top -n 1)")
    elif cmd == "find":
        for a in args:
            if a in FIND_BAD or a.startswith("-fprint") or a.startswith("-fls"):
                raise ToolError("find: opzione non ammessa: %s" % a)
    elif cmd == "logcat":
        if not any(has_flag(a, "d") for a in args):
            raise ToolError("logcat richiede -d (dump e uscita)")
        for a in args:
            if a.startswith("--"):
                if not a.startswith("--pid="):
                    raise ToolError("logcat: opzione lunga non ammessa: %s" % a)
            elif has_flag(a, LOGCAT_BAD_SHORT):
                raise ToolError("logcat: opzioni -c/-f/-r/-G (e affini) non ammesse: %s" % a)
    elif cmd == "pm":
        if not args or args[0] not in ("list", "path", "dump"):
            raise ToolError("pm consentito solo con list, path, dump")
    elif cmd == "wm":
        if args not in (["size"], ["density"]):
            raise ToolError("wm consentito solo come 'wm size' o 'wm density' (senza argomenti)")
    elif cmd == "settings":
        if len(args) < 2 or args[0] not in ("get", "list"):
            raise ToolError("settings consentito solo con get/list")
    elif cmd == "cmd":
        if args[:1] == ["webviewupdate"]:
            if len(args) > 1 and args[1] not in ("help", "-h", "--help"):
                raise ToolError("cmd webviewupdate: sottocomandi non ammessi (usa dumpsys webviewupdate)")
        elif args[:1] == ["package"] and args[1:2] and args[1] in ("list", "resolve-activity",
                                                                   "query-activities", "path"):
            pass
        else:
            raise ToolError("cmd consentito solo con 'webviewupdate' o 'package list'")
    elif cmd == "dumpsys":
        for a in args:
            if a.lower() in DUMPSYS_BAD or a.startswith("+"):
                raise ToolError("dumpsys: argomento che modifica lo stato non ammesso: %s" % a)
        if "deviceidle" in args and len(args) > 1:
            raise ToolError("dumpsys deviceidle: sottocomandi non ammessi")
    elif cmd == "env":
        if args:
            raise ToolError("env consentito solo senza argomenti")
    elif cmd == "date":
        for a in args:
            if not (a.startswith("+") or a in ("-u", "--utc", "-R")):
                raise ToolError("date consentito solo in lettura (+FORMAT, -u)")
    elif cmd == "ip":
        if any(a.startswith("-") and a not in IP_FLAGS for a in args):
            raise ToolError("ip: opzione non ammessa in lettura")
        words = [a for a in args if not a.startswith("-")]
        if words and words[0] not in IP_OBJECTS:
            raise ToolError("ip: oggetto non ammesso in lettura: %s" % words[0])
        if len(words) > 1 and words[1] not in IP_READ_VERBS:
            raise ToolError("ip: ammessi solo show/list/get")
    elif cmd == "ifconfig":
        if len(args) > 2 or any(a.lower() in ("up", "down") for a in args):
            raise ToolError("ifconfig consentito solo in lettura (es. ifconfig wlan0)")
        if len(args) == 2 and not args[0].startswith("-"):
            raise ToolError("ifconfig consentito solo in lettura (es. ifconfig wlan0)")
    elif cmd == "ss":
        for a in args:
            if has_flag(a, "KD") or a.startswith("--k") or a.startswith("--d"):
                raise ToolError("ss -K/-D non ammesso")
    elif cmd == "sort":
        for a in args:
            if a.startswith("--"):
                raise ToolError("sort: opzioni lunghe non ammesse")
            elif has_flag(a, "o") and not a.startswith("-k") and not a.startswith("-t"):
                raise ToolError("sort -o non ammesso")
    elif cmd == "uniq":
        for i, a in enumerate(args):
            if not (a.startswith("-") or (a.isdigit() and i and args[i - 1] in ("-f", "-s", "-w"))):
                raise ToolError("uniq in pipe: solo opzioni (nessun file di input/output)")


def validate_read_command(command):
    if command.split()[:1] == ["service"] and command.split()[1:2] not in (["list"], ["check"]):
        raise ToolError("service consentito solo con list/check")
    segs = split_pipeline(command, allow_pipe=True)
    for i, t in enumerate(segs):
        check_read_segment(t, i == 0)
    return command


# ---------------------------------------------------------------------------
# Classificazione: LETTURA e SICURO partono subito; CONFERMA e CRITICO chiedono
# ---------------------------------------------------------------------------

LETTURA, SICURO, CONFERMA, CRITICO = "LETTURA", "SICURO", "CONFERMA", "CRITICO"

AM_SAFE = set(["start", "start-activity", "startservice", "start-service", "force-stop", "kill"])
PM_SAFE = set(["grant", "revoke", "enable", "unhide", "unsuspend"])
INPUT_SOURCES = set(["touchscreen", "touchpad", "touchnavigation", "keyboard", "mouse", "stylus",
                     "trackball", "gamepad", "dpad", "joystick"])
INPUT_SUBS = set(["tap", "swipe", "text", "keyevent", "press", "draganddrop", "roll"])
POWER_KEYS = set(["26", "223", "276", "KEYCODE_POWER", "POWER", "KEYCODE_SLEEP", "SLEEP",
                  "KEYCODE_SOFT_SLEEP", "SOFT_SLEEP"])

# pacchetti la cui rimozione puo' bloccare la radio o togliere funzioni dell'auto
VITAL_PATTERNS = ["android", "com.android.systemui", "com.android.shell", "com.android.settings",
                  "com.android.providers*", "com.android.inputmethod*", "com.android.packageinstaller",
                  "com.android.bluetooth", "com.android.chrome", "com.google.android.webview",
                  "com.android.webview", "com.android.launcher*", "com.sprd*", "com.spreadtrum*",
                  "com.syu", "com.syu.*"]
# com.syu accessori: conferma semplice
SYU_ACCESSORY = set("com.syu." + x for x in
                    "music video gallery filemanager tv av market guide cs sha frontvideo "
                    "rightcamera carmark canbusdvr carradio".split())

SENSITIVE_SETTINGS = ("adb_", "development_settings", "airplane_mode", "wifi_on", "bluetooth_on",
                      "device_provisioned", "user_setup_complete", "accessibility", "install_non_market",
                      "input_method", "usb_", "verifier", "location_providers")

_PKG_RX = re.compile(r"(?<![A-Za-z0-9_.])(android|com(?:\.[A-Za-z0-9_]+)+)(?![A-Za-z0-9_])")
_CRITICAL_CMD = re.compile(
    r"(?i)(?<![A-Za-z0-9_\-])(reboot|shutdown|poweroff|recovery|bootloader|fastboot|dd|mkfs\S*|flash\S*|wipe\S*|"
    r"format|remount|setprop|stop|start-stop-daemon|setenforce)(?![A-Za-z0-9_\-])|MASTER_CLEAR|FACTORY_RESET|"
    r"adb_enabled|development_settings_enabled|persist\.sys\.usb|sys\.usb\.config")

_UNINSTALL = re.compile(r"^\s*pm\s+uninstall(?:\s+-k|\s+--user\s+\d+)*\s+([A-Za-z0-9_.]+)\s*$")

_DESCRIPTIONS = [
    (r"\b(pm|package)\s+uninstall\b", "DISINSTALLA un pacchetto (app utente: cancellata con i suoi dati)"),
    (r"\b(pm|package)\s+(disable|disable-user)\b", "DISATTIVA un pacchetto (reversibile con pm enable)"),
    (r"\b(pm|package)\s+clear\b", "CANCELLA TUTTI I DATI di un'app (irreversibile)"),
    (r"\b(pm|package)\s+(hide|suspend)\b", "NASCONDE o sospende un pacchetto"),
    (r"(?<![\w-])(rm|rmdir|unlink)(?![\w-])|-delete\b", "CANCELLA file o cartelle (irreversibile)"),
    (r"(?<![\w-])(mv|cp)(?![\w-])", "SPOSTA o copia file (puo' sovrascrivere)"),
    (r">", "SCRIVE su un file (puo' sovrascrivere)"),
    (r"(?<![\w-])reboot(?![\w-])", "RIAVVIA la radio (l'ADB di rete potrebbe non tornare)"),
    (r"\bsettings\s+(put|delete|reset)\b", "MODIFICA un'impostazione Android"),
    (r"\bsetprop\b", "MODIFICA una proprieta' di sistema"),
    (r"\bam\s+broadcast\b", "INVIA un segnale di sistema (broadcast): effetto dipende dal ricevente"),
    (r"(?<![\w-])(dd|mkfs\S*|flash\S*|format|wipe\S*)(?![\w-])", "SCRITTURA/FORMATTAZIONE a basso livello"),
    (r"MASTER_CLEAR|FACTORY_RESET", "RIPRISTINO DI FABBRICA"),
    (r"adb_enabled|sys\.usb|persist\.sys\.usb", "TOCCA il debug ADB/USB: puo' tagliare il collegamento"),
    (r"\bcmd\s+package\s+set-home-activity\b|\bpm\s+set-home-activity\b", "CAMBIA il launcher predefinito"),
]


def _matches(pkg, patterns):
    return any(fnmatch.fnmatchcase(pkg.lower(), p) for p in patterns)


def vital_packages(text):
    found = []
    for p in _PKG_RX.findall(text):
        if p.lower() not in SYU_ACCESSORY and _matches(p, VITAL_PATTERNS) and p not in found:
            found.append(p)
    return found


def is_safe_action(command):
    """True solo per un singolo comando reversibile, senza pipe ne' operatori."""
    try:
        t = split_pipeline(command, allow_pipe=False)[0]
    except ToolError:
        return False
    cmd, args = t[0], t[1:]
    if "#" in command or any(c in command for c in "*?["):
        return False
    if cmd == "am":
        if not args or args[0] not in AM_SAFE:
            return False
        if _CRITICAL_CMD.search(command):
            return False
        if args[0] in ("force-stop", "kill"):
            return not vital_packages(command)
        return True
    if cmd == "pm":
        if not args or args[0] not in PM_SAFE:
            return False
        return not (args[0] == "revoke" and vital_packages(command))
    if cmd == "settings":
        if len(args) != 4 or args[0] != "put" or args[1] not in ("system", "secure", "global"):
            return False
        return not any(w in args[2].lower() for w in SENSITIVE_SETTINGS)
    if cmd == "input":
        i = 1 if args and args[0] in INPUT_SOURCES else 0
        if len(args) <= i or args[i] not in INPUT_SUBS:
            return False
        return not any(x.upper() in POWER_KEYS for x in args[i + 1:])
    return False


def classify(command):
    """Restituisce (livello, [descrizioni]). Nel dubbio: CONFERMA."""
    if not isinstance(command, str) or not command.strip():
        raise ToolError("comando vuoto")
    if len(command) > MAX_CMD_LEN:
        raise ToolError("comando troppo lungo (max %d)" % MAX_CMD_LEN)
    if "\x00" in command:
        raise ToolError("carattere NUL non ammesso")
    try:
        validate_read_command(command)
        return LETTURA, []
    except ToolError:
        pass
    if is_safe_action(command):
        return SICURO, []
    if re.search(r"\b(pm|package)\s+uninstall\b", command) and not _UNINSTALL.match(command):
        raise ToolError("disinstallazioni: un solo 'pm uninstall --user 0 <pacchetto>' per comando "
                        "(serve per il backup APK); per piu' pacchetti usa adb_batch")
    notes = [d for rx, d in _DESCRIPTIONS if re.search(rx, command, re.I)]
    if not notes:
        notes = ["Comando non riconosciuto come sicuro: puo' modificare la radio"]
    level = CONFERMA
    vital = vital_packages(command)
    if vital:
        level = CRITICO
        notes.append("RISCHIO BLOCCO: tocca componenti vitali: %s" % ", ".join(vital))
        if any(p in ("com.android.chrome", "com.google.android.webview") for p in vital):
            notes.append("Chrome e' il motore WebView della radio: senza, un launcher WebView non parte")
    if _CRITICAL_CMD.search(command):
        level = CRITICO
    return level, notes


# ---------------------------------------------------------------------------
# Registro, rollback, backup APK
# ---------------------------------------------------------------------------

def journal(name, line):
    folder = os.path.join(workspace(), "registro")
    os.makedirs(folder, exist_ok=True)
    stamp = datetime.datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    with open(os.path.join(folder, name), "a", encoding="utf-8") as f:
        f.write("%s\t%s\n" % (stamp, visible(line)))


def inverse_command(command, serial):
    """Comando che annulla l'operazione, oppure None."""
    try:
        t = split_pipeline(command, allow_pipe=False)[0]
    except ToolError:
        return None
    if t[0] == "settings" and len(t) >= 4 and t[1] in ("put", "delete"):
        rc, out, _ = run_adb(["shell", "settings get %s '%s'" % (t[2], t[3].replace("'", ""))],
                             timeout=20, serial=serial)
        old = decode(out).strip()
        if rc != 0:
            return None
        if old == "null":
            return "settings delete %s %s" % (t[2], t[3])
        return "settings put %s %s '%s'" % (t[2], t[3], old.replace("'", ""))
    if t[0] == "pm" and len(t) >= 3:
        pkgs = [x for x in t[2:] if _PKG_RX.match(x)]
        back = {"disable": "pm enable", "disable-user": "pm enable", "enable": "pm disable-user --user 0",
                "hide": "pm unhide", "suspend": "pm unsuspend",
                "uninstall": "cmd package install-existing"}.get(t[1])
        if back and pkgs:
            return "%s %s" % (back, pkgs[0])
        if t[1] in ("grant", "revoke") and len(pkgs) and len(t) >= 4:
            return "pm %s %s %s" % ("revoke" if t[1] == "grant" else "grant", t[-2], t[-1])
    return None


def backup_apks(pkg, serial):
    """Copia gli APK del pacchetto prima di disinstallarlo. Errore = non si procede."""
    if not re.match(r"^[A-Za-z0-9_.]+$", pkg):
        raise ToolError("nome pacchetto non valido per il backup: %s" % pkg)
    rc, out, err = run_adb(["shell", "pm path " + pkg], timeout=30, serial=serial)
    paths = [l[8:].strip() for l in decode(out).splitlines() if l.startswith("package:")]
    if not paths:
        raise ToolError("backup APK impossibile: %s non trovato" % pkg)
    stamp = datetime.datetime.now().strftime("%Y%m%d_%H%M%S")
    for p in paths:
        dest = safe_local_path("backup_apk/%s/%s_%s" % (pkg, stamp, posixpath.basename(p)))
        os.makedirs(os.path.dirname(dest), exist_ok=True)
        rc, out, err = run_adb(["pull", p, dest], timeout=180, serial=serial)
        if rc != 0 or not os.path.isfile(dest):
            raise ToolError("backup APK fallito per %s: operazione annullata" % pkg)


def run_shell(command, level, serial, timeout):
    """Esegue un comando gia' autorizzato. Restituisce (testo, errore)."""
    if level != LETTURA:
        m = _UNINSTALL.match(command)
        if m:
            backup_apks(m.group(1), serial)
        undo = inverse_command(command, serial)
        journal("operazioni.log", "[%s] %s" % (level, command))
        if undo:
            journal("rollback.txt", "adb %sshell \"%s\"" % ("-s %s " % serial if serial else "", undo))
    rc, out, err = run_adb(["shell", command], timeout=timeout, serial=serial)
    text, is_err = shell_result(rc, out, err, strict=level != LETTURA)
    if level != LETTURA:
        journal("operazioni.log", "  esito: %s" % ("ERRORE" if is_err else "ok"))
    return text, is_err


# ---------------------------------------------------------------------------
# Conferma y/n in una finestra di console separata
# ---------------------------------------------------------------------------

def visible(s):
    """Rende visibili a capo e caratteri di controllo: nulla puo' nascondersi a video."""
    return "".join(c if c.isprintable() else repr(c)[1:-1] for c in str(s))


def confirm_dialog(payload, fin, fout):
    """Dialogo a console. Restituisce la lista degli indici approvati."""
    items = payload["items"]

    def say(s=""):
        fout.write(s + "\n")
        fout.flush()

    def ask(prompt):
        fout.write(prompt)
        fout.flush()
        return fin.readline().strip()

    say("=" * 70)
    say("  PLANCIA ADB - CLAUDE CHIEDE CONFERMA")
    say("=" * 70)
    say("Radio: %s" % visible(payload.get("serial") or "(unico dispositivo collegato)"))
    say("Motivo dichiarato da Claude: %s" % visible(payload.get("motivo") or "-"))
    for n, it in enumerate(items, 1):
        say()
        say("[%d/%d] %s" % (n, len(items), "*** CRITICO ***" if it["livello"] == CRITICO else "Da confermare"))
        say("  Comando: %s" % visible(it["comando"]))
        for d in it["descrizioni"]:
            say("  -> %s" % d)
    say()

    def one(it, prompt_prefix=""):
        if it["livello"] == CRITICO:
            return ask(prompt_prefix + "CRITICO: digita CONFERMO per procedere (altro = no): ") == "CONFERMO"
        return ask(prompt_prefix + "Procedo? (y/n): ").lower() == "y"

    everything = list(range(len(items)))
    if len(items) == 1:
        return everything if one(items[0]) else []
    critical = any(it["livello"] == CRITICO for it in items)
    word = "CONFERMO" if critical else "y"
    ans = ask("%s = approva TUTTI i %d | u = uno alla volta | n = annulla: " % (word, len(items)))
    if ans == word or (not critical and ans.lower() == "y"):
        return everything
    if ans.lower() == "u":
        return [i for i, it in enumerate(items)
                if one(it, "[%d] %s\n  " % (i + 1, visible(it["comando"])))]
    return []


def confirm_main(folder):
    """Processo figlio: gira nella nuova finestra."""
    with open(os.path.join(folder, "richiesta.json"), "r", encoding="utf-8") as f:
        payload = json.load(f)
    with open("CONIN$", "r") as fin, open("CONOUT$", "w", errors="replace") as fout:
        try:
            import winsound
            winsound.MessageBeep(winsound.MB_ICONEXCLAMATION)
        except Exception:
            pass
        approved = confirm_dialog(payload, fin, fout)
    with open(os.path.join(folder, "risposta.json"), "w", encoding="utf-8") as f:
        json.dump(approved, f)
    return APPROVED_RC


def open_confirm(payload):
    """Apre la finestra. Restituisce (processo, cartella). Senza console: rifiuto."""
    if os.name != "nt":
        raise ToolError("conferma a console disponibile solo su Windows: operazione rifiutata")
    folder = tempfile.mkdtemp(prefix="plancia_ok_")
    with open(os.path.join(folder, "richiesta.json"), "w", encoding="utf-8") as f:
        json.dump(payload, f)
    proc = subprocess.Popen([sys.executable, "-I", os.path.abspath(__file__), "--confirm", folder],
                            creationflags=0x00000010)  # CREATE_NEW_CONSOLE
    return proc, folder


PENDING = {}  # al massimo una conferma aperta


def wait_confirm(req_id):
    p = PENDING.get(req_id)
    if not p:
        raise ToolError("nessuna conferma in attesa con id %s" % req_id)
    try:
        rc = p["proc"].wait(timeout=WAIT_CONFIRM_S)
    except subprocess.TimeoutExpired:
        return result("IN ATTESA: la finestra di conferma e' aperta sul PC e non ha ancora risposta. "
                      "NON ripetere il comando: chiama adb_attendi_conferma con id=%s." % req_id)
    del PENDING[req_id]
    approved = []
    if rc == APPROVED_RC:
        try:
            with open(os.path.join(p["folder"], "risposta.json"), "r", encoding="utf-8") as f:
                approved = json.load(f)
        except (OSError, ValueError):
            approved = []
    shutil.rmtree(p["folder"], ignore_errors=True)
    if time.time() - p["created"] > CONFIRM_EXPIRY_S:
        approved = []
    journal("operazioni.log", "conferma %s: approvati %d di %d" % (req_id, len(approved), p["total"]))
    if not approved:
        return result("RIFIUTATO dall'utente (o finestra chiusa): nulla e' stato eseguito. "
                      "Non riproporre lo stesso comando.", True)
    return p["action"](approved)


def ask_user(items, motivo, serial, action):
    if PENDING:
        raise ToolError("c'e' gia' una conferma aperta (id=%s): chiama adb_attendi_conferma"
                        % next(iter(PENDING)))
    proc, folder = open_confirm({"items": items, "motivo": motivo, "serial": serial})
    req_id = os.path.basename(folder)[-8:]
    PENDING[req_id] = {"proc": proc, "folder": folder, "action": action,
                       "created": time.time(), "total": len(items)}
    return wait_confirm(req_id)


# ---------------------------------------------------------------------------
# Esito comandi shell
# ---------------------------------------------------------------------------

_ADB_LEVEL_ERR = re.compile(r"(?im)^(adb: |error: )")


def shell_result(rc, out, err, strict=False):
    o, e = decode(out), decode(err)
    text = o
    if e.strip():
        text += ("\n" if text and not text.endswith("\n") else "") + "[stderr] " + e.strip()
    adb_failed = rc != 0 and bool(_ADB_LEVEL_ERR.search(e))
    is_err = adb_failed
    if rc != 0 and not adb_failed:
        text += "\n[exit code %d]" % rc
        if strict:
            is_err = True
    if strict and re.search(r"(?i)\b(error:|exception|failure)", o + e):
        is_err = True
    if not text.strip():
        text = "(nessun output)"
    return text, is_err


# ---------------------------------------------------------------------------
# Tool
# ---------------------------------------------------------------------------

def tool_adb_devices(a):
    ws = workspace()
    try:
        os.makedirs(ws, exist_ok=True)
    except OSError:
        pass
    adb = find_adb()
    if not adb:
        raise ToolError("adb.exe non trovato. workspace: %s. Installa Android Platform-Tools "
                        "(winget install --id Google.PlatformTools -e)." % ws)
    rc, out, err = run_adb(["devices", "-l"], timeout=30)
    o, e = decode(out).strip(), decode(err).strip()
    lines = ["adb: " + adb, "workspace: " + ws, "--- adb devices -l ---", o]
    if e:
        lines.append("[stderr] " + e)
    seen_header, devs = False, 0
    for ln in o.splitlines():
        if ln.startswith("List of devices"):
            seen_header = True
            continue
        if seen_header and ln.strip() and not ln.startswith("*"):
            devs += 1
    if devs == 0:
        lines.append("(nessun dispositivo collegato: usa adb_connect)")
    return result(truncate("\n".join(lines)), is_error=(rc != 0))


def tool_adb_connect(a):
    host = get_str(a, "host", maxlen=80)
    target, ip, port = validate_connect(host, a.get("port"))
    rc, out, err = run_adb(["connect", target], timeout=25)
    text = (decode(out) + decode(err)).strip()
    ok = (rc == 0 and re.search(r"(?i)(connected to|already connected)", text) is not None
          and re.search(r"(?i)(failed|cannot|unable|refused|timed out)", text) is None)
    if not ok:
        text += ("\nSuggerimenti: radio e PC sulla stessa rete 2.4 GHz; sulla radio abilita il "
                 "debug USB/ADB di rete (porta 5555); verifica con adb_devices.")
    return result(truncate("target: %s\n%s" % (target, text)), is_error=not ok)


def tool_adb_shell_read(a):
    command = validate_read_command(get_str(a, "command", maxlen=MAX_CMD_LEN))
    timeout = get_int(a, "timeout_sec", 30, 1, 120)
    rc, out, err = run_adb(["shell", command], timeout=timeout, serial=get_serial(a))
    text, is_err = shell_result(rc, out, err)
    return result(truncate(text), is_error=is_err)


_LOGCAT_TOK = re.compile(r"^(\*|[A-Za-z0-9_.\-]{1,64})(:[VDIWEFS])?$")


def tool_adb_logcat(a):
    lines = get_int(a, "lines", 150, 10, 500)
    spec = get_str(a, "filter_spec", required=False, maxlen=300)
    toks = spec.split() if spec else []
    if len(toks) > 12:
        raise ToolError("filter_spec: massimo 12 filtri")
    for tk in toks:
        if not _LOGCAT_TOK.match(tk):
            raise ToolError("filter_spec non valido: %r (formato Tag:Livello, es. ActivityManager:I *:S)" % tk)
    cmd = "logcat -d -t %d" % lines
    if toks:
        cmd += " " + " ".join("'%s'" % tk for tk in toks)
    rc, out, err = run_adb(["shell", cmd], timeout=45, serial=get_serial(a))
    text, is_err = shell_result(rc, out, err)
    return result(truncate(text, keep="tail"), is_error=is_err)


_NAME_RX = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._ \-]{0,80}$")


def tool_adb_screenshot(a):
    name = get_str(a, "filename", required=False, maxlen=90)
    if name is None:
        name = "screenshot_" + datetime.datetime.now().strftime("%Y%m%d_%H%M%S") + ".png"
    if not _NAME_RX.match(name):
        raise ToolError("filename non valido (solo nome file: lettere, cifre, . _ - e spazio)")
    if not name.lower().endswith(".png"):
        name += ".png"
    dest = safe_local_path("screenshots/" + name)
    rc, out, err = run_adb(["exec-out", "screencap", "-p"], timeout=40, serial=get_serial(a))
    if rc != 0 or not out:
        t, _ = shell_result(rc, b"", err)
        raise ToolError("screencap fallito: %s" % t)
    if out[:4] != b"\x89PNG":
        raise ToolError("l'output di screencap non e' un PNG valido (intestazione errata)")
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    with open(dest, "wb") as f:
        f.write(out)
    dims = ""
    if len(out) >= 24:
        w, h = struct.unpack(">II", out[16:24])
        dims = " %dx%d" % (w, h)
    msg = "Screenshot salvato: %s (%d byte,%s)" % (dest, len(out), dims)
    img = out if len(out) <= MAX_IMAGE_BYTES else None
    if img is None:
        msg += "\n(immagine troppo grande per l'anteprima inline)"
    return result(msg, image_png=img)


def tool_adb_pull(a):
    remote = validate_pull_remote(get_str(a, "remote_path", maxlen=400))
    local = get_str(a, "local_name", required=False, maxlen=300)
    if local is None:
        local = "pulled/" + (posixpath.basename(remote) or "pulled_item")
    dest = safe_local_path(local)
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    rc, out, err = run_adb(["pull", remote, dest], timeout=180, serial=get_serial(a))
    text = (decode(out) + decode(err)).strip()
    ok = rc == 0 and not re.search(r"(?i)(error|failed|does not exist|no such)", text)
    if ok and os.path.isfile(dest):
        text += "\nSalvato in: %s (%d byte)" % (dest, os.path.getsize(dest))
    elif ok:
        text += "\nSalvato in: %s" % dest
    return result(truncate(text), is_error=not ok)


def tool_adb_push(a):
    src = safe_local_path(get_str(a, "local_name", maxlen=300), must_exist=True)
    remote = _norm_remote(get_str(a, "remote_path", maxlen=400))
    serial = get_serial(a)

    def do(_=None):
        rc, out, err = run_adb(["push", src, remote], timeout=180, serial=serial)
        text = (decode(out) + decode(err)).strip()
        ok = rc == 0 and not re.search(r"(?i)(error|failed|no such|denied)", text)
        return result(truncate(text), is_error=not ok)

    if any(_under(remote, x) for x in PUSH_ALLOWED):
        return do()
    item = {"comando": "adb push %s %s" % (src, remote), "livello": CONFERMA,
            "descrizioni": ["COPIA un file in un'area di sistema (puo' sovrascrivere)"]}
    return ask_user([item], get_str(a, "motivo", required=False), serial, do)


def tool_adb_install(a):
    apk = safe_local_path(get_str(a, "apk_name", maxlen=300), must_exist=True)
    if not apk.lower().endswith(".apk"):
        raise ToolError("solo file .apk")
    journal("operazioni.log", "install -r %s" % apk)
    rc, out, err = run_adb(["install", "-r", apk], timeout=300, serial=get_serial(a))
    text = (decode(out) + decode(err)).strip()
    ok = rc == 0 and "Success" in text
    return result(truncate(text), is_error=not ok)


def tool_adb_shell(a):
    command = get_str(a, "command", maxlen=MAX_CMD_LEN)
    level, notes = classify(command)
    serial = get_serial(a)
    timeout = get_int(a, "timeout_sec", 30, 1, 120)

    def do(_=None):
        text, is_err = run_shell(command, level, serial, timeout)
        return result(truncate(text), is_error=is_err)

    if level in (LETTURA, SICURO):
        return do()
    motivo = get_str(a, "motivo", maxlen=600)
    return ask_user([{"comando": command, "livello": level, "descrizioni": notes}], motivo, serial, do)


def tool_adb_batch(a):
    commands = a.get("commands")
    if not isinstance(commands, list) or not commands or not all(isinstance(c, str) for c in commands):
        raise ToolError("commands deve essere una lista di stringhe")
    if len(commands) > MAX_BATCH:
        raise ToolError("massimo %d comandi per lotto" % MAX_BATCH)
    plan = [(c,) + classify(c) for c in commands]
    serial = get_serial(a)
    ask_idx = [i for i, p in enumerate(plan) if p[1] in (CONFERMA, CRITICO)]

    def do(approved=()):
        ok_idx = set(ask_idx[k] for k in approved)
        out, errors = [], False
        for i, (cmd, level, _) in enumerate(plan):
            if i in ask_idx and i not in ok_idx:
                out.append("## %s\nNON ESEGUITO (rifiutato)" % cmd)
                continue
            try:
                text, is_err = run_shell(cmd, level, serial, 60)
            except ToolError as e:
                text, is_err = "Errore: %s" % e, True
            errors = errors or is_err
            out.append("## %s\n%s" % (cmd, truncate(text.strip(), 600)))
        return result(truncate("\n".join(out)), is_error=errors)

    if not ask_idx:
        return do()
    items = [{"comando": plan[i][0], "livello": plan[i][1], "descrizioni": plan[i][2]} for i in ask_idx]
    return ask_user(items, get_str(a, "motivo", maxlen=600), serial, do)


EXEC_FREE = (["version"], ["get-state"], ["get-serialno"], ["devices"])


def tool_adb_exec(a):
    args = a.get("args")
    if not isinstance(args, list) or not args or not all(isinstance(x, str) and x for x in args):
        raise ToolError("args deve essere una lista di stringhe, es. [\"reboot\"]")
    if args[0].startswith("-"):
        raise ToolError("opzioni globali di adb non ammesse (usa il parametro serial)")
    if args[0] in ("shell", "exec-out", "exec-in"):
        raise ToolError("per la shell usa adb_shell")
    if args[0] == "connect":
        raise ToolError("usa adb_connect")
    serial = get_serial(a)
    line = "adb " + " ".join(args)

    def do(_=None):
        if args[0] == "uninstall":
            backup_apks(args[-1], serial)
        if args not in EXEC_FREE:
            journal("operazioni.log", line)
        rc, out, err = run_adb(args, timeout=90, serial=serial)
        text = (decode(out) + decode(err)).strip() or "(nessun output)"
        return result(truncate(text), is_error=rc != 0)

    if args in EXEC_FREE:
        return do()
    critical = args[0] in ("reboot", "sideload", "root", "unroot", "remount", "restore", "tcpip", "usb",
                           "disable-verity", "enable-verity", "kill-server") or bool(vital_packages(line))
    notes = {"reboot": "RIAVVIA la radio (l'ADB di rete potrebbe non tornare)",
             "uninstall": "DISINSTALLA un'app (prima salvo l'APK in backup_apk)",
             "tcpip": "CAMBIA la modalita' di collegamento ADB",
             "usb": "CAMBIA la modalita' di collegamento ADB",
             "sideload": "SCRIVE un aggiornamento di sistema"}.get(args[0], "Comando adb che puo' modificare la radio")
    item = {"comando": line, "livello": CRITICO if critical else CONFERMA, "descrizioni": [notes]}
    return ask_user([item], get_str(a, "motivo", maxlen=600), serial, do)


def tool_adb_attendi_conferma(a):
    return wait_confirm(get_str(a, "id", maxlen=20))


SERIAL_PROP = {"serial": {"type": "string",
                          "description": "Seriale ADB (es. 192.168.1.50:5555). Opzionale se un solo dispositivo."}}


def _schema(props, required=None):
    d = {"type": "object", "properties": props, "additionalProperties": False}
    if required:
        d["required"] = required
    return d


def _with_serial(props):
    p = dict(props)
    p.update(SERIAL_PROP)
    return p


TOOLS = [
    {"name": "adb_devices",
     "description": "Elenca i dispositivi ADB (adb devices -l) e mostra percorso di adb.exe e workspace.",
     "inputSchema": _schema({}),
     "annotations": {"readOnlyHint": True, "openWorldHint": False}},
    {"name": "adb_connect",
     "description": "Collega via TCP/IP una radio Android (default porta 5555). Solo IP privati LAN o loopback, IPv4/IPv6.",
     "inputSchema": _schema({"host": {"type": "string", "description": "IP della radio, es. 192.168.1.50"},
                             "port": {"type": "integer", "description": "Porta TCP (1-65535), default 5555"}},
                            ["host"]),
     "annotations": {"readOnlyHint": False, "destructiveHint": False, "openWorldHint": False}},
    {"name": "adb_shell_read",
     "description": ("Esegue un comando shell Android di SOLA LETTURA (allowlist: cat, ls, stat, getprop, dumpsys, ps, "
                     "top -n, df, du, free, uptime, uname, id, whoami, date, ip, ifconfig, netstat, ss, grep, egrep, "
                     "fgrep, head, tail, wc, find (no -exec/-delete), readlink, realpath, md5sum, sha256sum, echo, env, "
                     "printenv, logcat -d, pm list/path/dump, wm size/density, settings get/list, "
                     "cmd webviewupdate|package list). Pipe solo verso grep/egrep/fgrep/head/tail/wc/sort/uniq/cut/tr."),
     "inputSchema": _schema(_with_serial({"command": {"type": "string", "description": "Comando, es. getprop ro.build.version.release"},
                                          "timeout_sec": {"type": "integer", "description": "1-120, default 30"}}),
                            ["command"]),
     "annotations": {"readOnlyHint": True, "openWorldHint": False}},
    {"name": "adb_logcat",
     "description": "Legge il logcat (logcat -d -t N). lines 10-500 (default 150), filter_spec opzionale tipo 'ActivityManager:I *:S'.",
     "inputSchema": _schema(_with_serial({"lines": {"type": "integer", "description": "10-500, default 150"},
                                          "filter_spec": {"type": "string", "description": "Filtri Tag:Livello separati da spazio"}})),
     "annotations": {"readOnlyHint": True, "openWorldHint": False}},
    {"name": "adb_screenshot",
     "description": "Cattura uno screenshot PNG (exec-out screencap -p), lo salva in ADB_WORKSPACE\\screenshots e lo restituisce.",
     "inputSchema": _schema(_with_serial({"filename": {"type": "string", "description": "Nome file opzionale (solo nome, .png)"}})),
     "annotations": {"readOnlyHint": False, "destructiveHint": False, "openWorldHint": False}},
    {"name": "adb_pull",
     "description": "Copia un file dalla radio dentro ADB_WORKSPACE. Bloccati /proc /sys /dev.",
     "inputSchema": _schema(_with_serial({"remote_path": {"type": "string", "description": "Percorso assoluto sulla radio, es. /sdcard/log.txt"},
                                          "local_name": {"type": "string", "description": "Destinazione relativa a ADB_WORKSPACE (default pulled/<nome>)"}}),
                            ["remote_path"]),
     "annotations": {"readOnlyHint": False, "destructiveHint": False, "openWorldHint": False}},
    {"name": "adb_push",
     "description": "Copia un file da ADB_WORKSPACE verso la radio. Fuori da /sdcard, /storage, /data/local/tmp chiede conferma all'utente.",
     "inputSchema": _schema(_with_serial({"motivo": {"type": "string"}, "local_name": {"type": "string", "description": "File dentro ADB_WORKSPACE"},
                                          "remote_path": {"type": "string", "description": "Destinazione, es. /sdcard/Download/file.txt"}}),
                            ["local_name", "remote_path"]),
     "annotations": {"readOnlyHint": False, "destructiveHint": True, "openWorldHint": False}},
    {"name": "adb_install",
     "description": "Installa un .apk presente in ADB_WORKSPACE (adb install -r).",
     "inputSchema": _schema(_with_serial({"apk_name": {"type": "string", "description": "File .apk dentro ADB_WORKSPACE"}}),
                            ["apk_name"]),
     "annotations": {"readOnlyHint": False, "destructiveHint": True, "openWorldHint": False}},
    {"name": "adb_shell",
     "description": ("Shell Android completa. Letture e azioni reversibili (am start/force-stop, input, settings put, "
                     "pm grant/revoke/enable) partono subito; qualsiasi altro comando, anche distruttivo, apre sul PC "
                     "una finestra y/n. Indicare sempre motivo."),
     "inputSchema": _schema(_with_serial({"command": {"type": "string"}, "motivo": {"type": "string", "description": "In italiano, per l'utente: cosa fa e perche'. Mostrato nella finestra y/n"},
                                          "timeout_sec": {"type": "integer", "description": "1-120, default 30"}}),
                            ["command"]),
     "annotations": {"readOnlyHint": False, "destructiveHint": True, "openWorldHint": False}},
    {"name": "adb_batch",
     "description": ("Fino a 40 comandi shell con UNA sola finestra di conferma per tutti quelli che la richiedono "
                     "(l'utente puo' approvare tutto o uno alla volta). Usare per il debloat."),
     "inputSchema": _schema(_with_serial({"commands": {"type": "array", "items": {"type": "string"}}, "motivo": {"type": "string", "description": "In italiano, per l'utente: cosa fa e perche'. Mostrato nella finestra y/n"}}),
                            ["commands", "motivo"]),
     "annotations": {"readOnlyHint": False, "destructiveHint": True, "openWorldHint": False}},
    {"name": "adb_exec",
     "description": "Sottocomandi adb non-shell (es. [\"reboot\"], [\"uninstall\",\"pkg\"]). Chiedono conferma y/n.",
     "inputSchema": _schema(_with_serial({"args": {"type": "array", "items": {"type": "string"}}, "motivo": {"type": "string", "description": "In italiano, per l'utente: cosa fa e perche'. Mostrato nella finestra y/n"}}),
                            ["args"]),
     "annotations": {"readOnlyHint": False, "destructiveHint": True, "openWorldHint": False}},
    {"name": "adb_attendi_conferma",
     "description": "Attende la risposta a una finestra y/n ancora aperta ed esegue se approvata.",
     "inputSchema": _schema({"id": {"type": "string"}}, ["id"]),
     "annotations": {"readOnlyHint": False, "destructiveHint": True, "openWorldHint": False}},
]

TOOL_FUNCS = {
    "adb_devices": tool_adb_devices,
    "adb_connect": tool_adb_connect,
    "adb_shell_read": tool_adb_shell_read,
    "adb_logcat": tool_adb_logcat,
    "adb_screenshot": tool_adb_screenshot,
    "adb_pull": tool_adb_pull,
    "adb_push": tool_adb_push,
    "adb_install": tool_adb_install,
    "adb_shell": tool_adb_shell,
    "adb_batch": tool_adb_batch,
    "adb_exec": tool_adb_exec,
    "adb_attendi_conferma": tool_adb_attendi_conferma,
}


def call_tool(name, arguments):
    fn = TOOL_FUNCS.get(name) if isinstance(name, str) else None
    if fn is None:
        raise RpcError(-32602, "Tool sconosciuto: %s" % (name,))
    if arguments is None:
        arguments = {}
    if not isinstance(arguments, dict):
        return result("Errore: arguments deve essere un oggetto JSON", True)
    try:
        return fn(arguments)
    except ToolError as e:
        return result("Errore: %s" % e, True)
    except Exception as e:  # difesa: mai far cadere il server
        log(traceback.format_exc())
        return result("Errore interno: %s: %s" % (type(e).__name__, e), True)


# ---------------------------------------------------------------------------
# JSON-RPC
# ---------------------------------------------------------------------------

def dispatch(method, params):
    if not isinstance(params, dict):
        params = {}
    if method == "initialize":
        pv = params.get("protocolVersion")
        if not isinstance(pv, str) or not pv:
            pv = DEFAULT_PROTOCOL
        return {"protocolVersion": pv,
                "capabilities": {"tools": {"listChanged": False}},
                "serverInfo": {"name": SERVER_NAME, "version": SERVER_VERSION}}
    if method.startswith("notifications/"):
        return {}
    if method == "ping":
        return {}
    if method == "tools/list":
        return {"tools": TOOLS}
    if method == "tools/call":
        return call_tool(params.get("name"), params.get("arguments"))
    if method == "resources/list":
        return {"resources": []}
    if method == "resources/templates/list":
        return {"resourceTemplates": []}
    if method == "prompts/list":
        return {"prompts": []}
    if method == "logging/setLevel":
        return {}
    raise RpcError(-32601, "Method not found: %s" % method)


def handle_message(msg):
    if not isinstance(msg, dict):
        return {"jsonrpc": "2.0", "id": None,
                "error": {"code": -32600, "message": "Invalid Request"}}
    has_id = "id" in msg
    mid = msg.get("id")
    method = msg.get("method")
    if not isinstance(method, str):
        return None  # risposta del client o messaggio non gestibile
    try:
        res = dispatch(method, msg.get("params"))
    except RpcError as e:
        if not has_id:
            return None
        return {"jsonrpc": "2.0", "id": mid, "error": {"code": e.code, "message": e.message}}
    except Exception as e:
        log(traceback.format_exc())
        if not has_id:
            return None
        return {"jsonrpc": "2.0", "id": mid,
                "error": {"code": -32603, "message": "Internal error: %s" % e}}
    if not has_id:
        return None
    return {"jsonrpc": "2.0", "id": mid, "result": res}


def write_msg(obj):
    data = json.dumps(obj, ensure_ascii=False, separators=(",", ":")) + "\n"
    _OUT.write(data.encode("utf-8", "replace"))
    _OUT.flush()


def process_line(raw):
    line = raw.decode("utf-8", errors="replace").strip().lstrip("\ufeff")
    if not line:
        return
    try:
        msg = json.loads(line)
    except ValueError:
        write_msg({"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": "Parse error"}})
        return
    if isinstance(msg, list):
        if not msg:
            write_msg({"jsonrpc": "2.0", "id": None, "error": {"code": -32600, "message": "Invalid Request"}})
            return
        resps = [r for r in (handle_message(m) for m in msg) if r is not None]
        if resps:
            write_msg(resps)
        return
    resp = handle_message(msg)
    if resp is not None:
        write_msg(resp)


def main():
    global _OUT
    if len(sys.argv) == 3 and sys.argv[1] == "--confirm":
        return confirm_main(sys.argv[2])
    if len(sys.argv) == 2 and sys.argv[1] == "--test-conferma":
        items = [{"comando": "(PROVA: nessun comando verra' eseguito)", "livello": CONFERMA,
                  "descrizioni": ["Verifica della finestra: rispondi y"]}]
        proc, folder = open_confirm({"items": items, "motivo": "collaudo installazione", "serial": None})
        try:
            rc = proc.wait(timeout=180)
            with open(os.path.join(folder, "risposta.json"), encoding="utf-8") as f:
                ok = rc == APPROVED_RC and json.load(f) == [0]
        except (subprocess.TimeoutExpired, OSError, ValueError):
            proc.kill()
            ok = False
        shutil.rmtree(folder, ignore_errors=True)
        print("FINESTRA=OK" if ok else "FINESTRA=NO")
        return 0 if ok else 1
    # stdout riservato al protocollo: qualunque print() finisce su stderr
    _OUT = sys.stdout.buffer
    sys.stdout = sys.stderr
    log("%s %s avviato (workspace=%s)" % (SERVER_NAME, SERVER_VERSION, workspace()))
    stdin = sys.stdin.buffer
    while True:
        raw = stdin.readline()
        if not raw:
            break
        try:
            process_line(raw)
        except BrokenPipeError:
            break
        except Exception:
            log(traceback.format_exc())
    return 0


if __name__ == "__main__":
    sys.exit(main())
'@

$SelfTestCode = @'
import importlib.util
import json
import os
import subprocess
import sys
import threading


def main():
    py, script, ws = sys.argv[1], sys.argv[2], sys.argv[3]
    env = dict(os.environ)
    env["ADB_WORKSPACE"] = ws
    os.makedirs(ws, exist_ok=True)
    errlog = os.path.join(ws, "selftest_stderr.log")
    errf = open(errlog, "wb")
    p = subprocess.Popen([py, script], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                         stderr=errf, env=env)
    timer = threading.Timer(150, p.kill)
    timer.daemon = True
    timer.start()
    fails = []

    def check(name, cond, detail=""):
        if cond:
            print("PASS " + name)
        else:
            print("FAIL " + name + (" :: " + detail if detail else ""))
            fails.append(name)

    def send(o):
        p.stdin.write((json.dumps(o) + "\n").encode("utf-8"))
        p.stdin.flush()

    def recv():
        line = p.stdout.readline()
        if not line:
            return None
        return json.loads(line.decode("utf-8"))

    def rpc(i, method, params=None):
        m = {"jsonrpc": "2.0", "id": i, "method": method}
        if params is not None:
            m["params"] = params
        send(m)
        return recv()

    def call(i, name, args):
        r = rpc(i, "tools/call", {"name": name, "arguments": args})
        return (r or {}).get("result") or {}

    try:
        r = rpc(1, "initialize", {"protocolVersion": "2025-03-26", "capabilities": {},
                                  "clientInfo": {"name": "selftest", "version": "1"}})
        res = (r or {}).get("result") or {}
        check("initialize riflette protocolVersion",
              res.get("protocolVersion") == "2025-03-26" and
              res.get("serverInfo", {}).get("name") == "adb-plancia", str(r))
        send({"jsonrpc": "2.0", "method": "notifications/initialized"})
        r = rpc(2, "ping")
        check("notifications/initialized senza risposta", r is not None and r.get("id") == 2, str(r))
        r = rpc(3, "tools/list")
        names = [t["name"] for t in ((r or {}).get("result") or {}).get("tools", [])]
        expected = ["adb_devices", "adb_connect", "adb_shell_read", "adb_logcat", "adb_screenshot",
                    "adb_pull", "adb_push", "adb_install", "adb_shell", "adb_batch", "adb_exec",
                    "adb_attendi_conferma"]
        check("tools/list = 12 tool", len(names) == 12 and sorted(names) == sorted(expected), str(names))
        res = call(4, "adb_devices", {})
        txt = ""
        if res.get("content"):
            txt = res["content"][0].get("text", "")
        check("adb_devices isError=false", res.get("isError") is False, txt[:300])
        res = call(5, "adb_shell_read", {"command": "rm -rf /"})
        check("sicurezza: adb_shell_read 'rm -rf /' bloccato", res.get("isError") is True, str(res)[:200])
        res = call(6, "adb_connect", {"host": "8.8.8.8"})
        check("sicurezza: adb_connect IP pubblico bloccato", res.get("isError") is True, str(res)[:200])
        # classificazione: in processo, senza aprire finestre
        spec = importlib.util.spec_from_file_location("adbmcp", script)
        mod = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(mod)
        for cmd, atteso in [("getprop ro.build.id", "LETTURA"),
                            ("am force-stop com.waze", "SICURO"),
                            ("pm disable-user --user 0 com.waze", "CONFERMA"),
                            ("rm -rf /sdcard/x", "CONFERMA"),
                            ("reboot", "CRITICO"),
                            ("pm disable-user --user 0 com.syu.ms", "CRITICO")]:
            got = mod.classify(cmd)[0]
            check("sicurezza: %s -> %s" % (cmd, atteso), got == atteso, got)
        res = call(9, "adb_install", {"apk_name": "..\\evil.apk"})
        check("sicurezza: path traversal bloccato", res.get("isError") is True, str(res)[:200])
    except Exception as e:
        check("roundtrip JSON-RPC", False, "%s: %s" % (type(e).__name__, e))
    finally:
        try:
            p.stdin.close()
        except Exception:
            pass
        try:
            p.wait(timeout=10)
        except Exception:
            p.kill()
        timer.cancel()
        errf.close()
    if fails:
        try:
            with open(errlog, "rb") as f:
                print("--- stderr del server ---")
                print(f.read()[-1500:].decode("utf-8", "replace"))
        except Exception:
            pass
    print("RISULTATO: %d errori" % len(fails))
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
'@

$CfgHelperCode = @'
import datetime
import json
import os
import shutil
import sys

ENTRY_NAME = "adb-plancia"


def update(cfg, py, script, ws):
    data = {}
    existed = os.path.isfile(cfg)
    if existed and os.path.getsize(cfg) > 0:
        with open(cfg, "r", encoding="utf-8-sig") as f:
            raw = f.read()
        if raw.strip():
            try:
                data = json.loads(raw)
            except ValueError as e:
                print("JSON_INVALID=" + str(e))
                return 2
            if not isinstance(data, dict):
                print("JSON_INVALID=la radice non e' un oggetto")
                return 2
    servers = data.get("mcpServers")
    if servers is None:
        servers = {}
    if not isinstance(servers, dict):
        print("JSON_INVALID=mcpServers non e' un oggetto")
        return 2
    entry = {"command": py, "args": [script], "env": {"ADB_WORKSPACE": ws}}
    if existed and servers.get(ENTRY_NAME) == entry:
        print("STATUS=UNCHANGED")
        print("OTHER_SERVERS=" + ",".join(k for k in servers if k != ENTRY_NAME))
        return 0
    if existed:
        stamp = datetime.datetime.now().strftime("%Y%m%d_%H%M%S")
        bak = cfg + "." + stamp + ".bak"
        shutil.copy2(cfg, bak)
        print("BACKUP=" + bak)
    servers[ENTRY_NAME] = entry
    data["mcpServers"] = servers
    folder = os.path.dirname(cfg)
    if folder and not os.path.isdir(folder):
        os.makedirs(folder)
    tmp = cfg + ".tmp"
    with open(tmp, "w", encoding="utf-8", newline="\n") as f:
        json.dump(data, f, indent=2, ensure_ascii=False)
        f.write("\n")
    os.replace(tmp, cfg)
    print("STATUS=" + ("UPDATED" if existed else "CREATED"))
    print("OTHER_SERVERS=" + ",".join(k for k in servers if k != ENTRY_NAME))
    return 0


def verify(cfg, py, script, ws):
    with open(cfg, "rb") as f:
        raw = f.read()
    if raw.startswith(b"\xef\xbb\xbf"):
        print("VERIFY=FAIL BOM presente")
        return 4
    try:
        with open(cfg, "r", encoding="utf-8") as f:
            data = json.load(f)
    except Exception as e:
        print("VERIFY=FAIL JSON non valido: %s" % e)
        return 2
    entry = (data.get("mcpServers") or {}).get(ENTRY_NAME)
    if not isinstance(entry, dict):
        print("VERIFY=FAIL voce adb-plancia assente")
        return 3
    if entry.get("command") != py or entry.get("args") != [script] or \
            (entry.get("env") or {}).get("ADB_WORKSPACE") != ws:
        print("VERIFY=FAIL voce adb-plancia diversa dall'attesa")
        return 3
    if not os.path.isfile(entry["command"]) or not os.path.isfile(script):
        print("VERIFY=FAIL python.exe o adb_mcp.py non esistono")
        return 3
    print("VERIFY=OK")
    return 0


def main():
    mode = sys.argv[1]
    cfg, py, script, ws = sys.argv[2:6]
    return update(cfg, py, script, ws) if mode == "update" else verify(cfg, py, script, ws)


if __name__ == "__main__":
    sys.exit(main())
'@

# ---------------------------------------------------------------------------
# Funzioni di supporto
# ---------------------------------------------------------------------------

function Write-Step([string]$Text) { Write-Host ''; Write-Host ('>>> ' + $Text) -ForegroundColor Cyan }
function Write-Ok([string]$Text)   { Write-Host ('    [OK]  ' + $Text) -ForegroundColor Green }
function Write-Note([string]$Text) { Write-Host ('    [..]  ' + $Text) }
function Write-Warn([string]$Text) { Write-Host ('    [!!]  ' + $Text) -ForegroundColor Yellow }
function Write-Fail([string]$Text) { Write-Host ('    [ERR] ' + $Text) -ForegroundColor Red }

function Stop-Setup([string]$Message, [int]$Code = 1) {
    $script:ExitCode = $Code
    throw $Message
}

function ConvertTo-ArgString([string[]]$ArgList) {
    $parts = @()
    foreach ($a in $ArgList) {
        if ($null -eq $a) { $a = '' }
        if ($a -eq '' -or $a -match '[\s"]') {
            $q = $a -replace '(\\*)"', '$1$1\"'
            $q = $q -replace '(\\+)$', '$1$1'
            $parts += ('"' + $q + '"')
        } else {
            $parts += $a
        }
    }
    return ($parts -join ' ')
}

# Esegue un eseguibile catturando stdout/stderr (nessun problema di NativeCommandError in PS 5.1)
function Invoke-Native {
    param([string]$FilePath, [string[]]$ArgList = @(), [int]$TimeoutSec = 60)
    $res = [pscustomobject]@{ ExitCode = -1; StdOut = ''; StdErr = ''; TimedOut = $false }
    try {
        $psi = New-Object System.Diagnostics.ProcessStartInfo
        $psi.FileName = $FilePath
        $psi.Arguments = ConvertTo-ArgString $ArgList
        $psi.UseShellExecute = $false
        $psi.RedirectStandardOutput = $true
        $psi.RedirectStandardError = $true
        $psi.RedirectStandardInput = $true
        $psi.CreateNoWindow = $true
        $psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8
        $psi.StandardErrorEncoding = [System.Text.Encoding]::UTF8
        $p = New-Object System.Diagnostics.Process
        $p.StartInfo = $psi
        [void]$p.Start()
        $p.StandardInput.Close()
        $outTask = $p.StandardOutput.ReadToEndAsync()
        $errTask = $p.StandardError.ReadToEndAsync()
        if (-not $p.WaitForExit($TimeoutSec * 1000)) {
            try { $p.Kill() } catch { }
            $res.TimedOut = $true
            $res.StdErr = 'timeout'
            return $res
        }
        $p.WaitForExit()
        $res.ExitCode = [int]$p.ExitCode
        $res.StdOut = [string]$outTask.Result
        $res.StdErr = [string]$errTask.Result
    } catch {
        $res.StdErr = $_.Exception.Message
    }
    return $res
}

# Esegue un eseguibile lasciando l'output visibile in console (installazioni lunghe)
function Invoke-Console {
    param([string]$FilePath, [string[]]$ArgList)
    $p = Start-Process -FilePath $FilePath -ArgumentList (ConvertTo-ArgString $ArgList) -NoNewWindow -Wait -PassThru
    $p.WaitForExit()
    return [int]$p.ExitCode
}

function Update-SessionPath {
    $m = [Environment]::GetEnvironmentVariable('Path', 'Machine')
    $u = [Environment]::GetEnvironmentVariable('Path', 'User')
    $all = @()
    foreach ($s in @($m, $u, $env:Path)) { if ($s) { $all += ($s -split ';') } }
    $seen = @{}
    $out = @()
    foreach ($e in $all) {
        $k = $e.Trim().TrimEnd('\').ToLowerInvariant()
        if ($k -and -not $seen.ContainsKey($k)) { $seen[$k] = 1; $out += $e.Trim() }
    }
    $env:Path = ($out -join ';')
}

function Test-WingetOk([int]$Code) {
    # 0 = ok; 0x8A150061 = gia' installato; 0x8A15002B = nessun aggiornamento applicabile
    return ($Code -eq 0 -or $Code -eq -1978335135 -or $Code -eq -1978335189)
}

function Get-WingetPath {
    $w = Get-Command winget.exe -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $w) { $w = Get-Command winget -ErrorAction SilentlyContinue | Select-Object -First 1 }
    if ($w) { return $w.Source }
    return $null
}

function Assert-Winget {
    $w = Get-WingetPath
    if (-not $w) {
        Write-Fail 'winget (Gestione pacchetti di Windows) non trovato.'
        Write-Host ''
        Write-Host '    Installa manualmente quanto serve e poi rilancia questo script:' -ForegroundColor Yellow
        Write-Host '      - Python 3 : https://www.python.org/downloads/windows/  (spunta "Add python.exe to PATH")'
        Write-Host '      - ADB      : https://developer.android.com/tools/releases/platform-tools  (estrai e aggiungi la cartella al PATH)'
        Write-Host '      - winget   : installa/aggiorna "Programma di installazione app" dal Microsoft Store'
        Stop-Setup 'winget non disponibile: installazione automatica impossibile.' 2
    }
    return $w
}

function Test-PythonExe([string]$Exe) {
    if ([string]::IsNullOrWhiteSpace($Exe)) { return $false }
    if (-not (Test-Path -LiteralPath $Exe -PathType Leaf)) { return $false }
    if ($Exe -match '\\WindowsApps\\') { return $false }
    $r = Invoke-Native $Exe @('--version') 20
    if ($r.ExitCode -ne 0) { return $false }
    $m = [regex]::Match(($r.StdOut + ' ' + $r.StdErr), 'Python\s+3\.(\d+)')
    if (-not $m.Success) { return $false }
    return ([int]$m.Groups[1].Value -ge 8)
}

function Find-Python {
    $cands = New-Object System.Collections.ArrayList
    $launcher = Get-Command py.exe -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($launcher) {
        $r = Invoke-Native $launcher.Source @('-3', '-X', 'utf8', '-c', 'import sys;print(sys.executable)') 20
        if ($r.ExitCode -eq 0) {
            $first = ($r.StdOut -split "`r?`n" | Where-Object { $_.Trim() } | Select-Object -First 1)
            if ($first) { [void]$cands.Add($first.Trim()) }
        }
    }
    foreach ($name in @('python.exe', 'python3.exe')) {
        foreach ($c in @(Get-Command $name -All -ErrorAction SilentlyContinue)) {
            if ($c.Source) { [void]$cands.Add($c.Source) }
        }
    }
    $patterns = @()
    if ($env:LOCALAPPDATA) { $patterns += (Join-Path $env:LOCALAPPDATA 'Programs\Python\Python3*\python.exe') }
    if ($env:ProgramFiles) { $patterns += (Join-Path $env:ProgramFiles 'Python3*\python.exe') }
    $patterns += 'C:\Program Files\Python3*\python.exe'
    $patterns += 'C:\Python3*\python.exe'
    foreach ($pat in $patterns) {
        $hits = @(Get-ChildItem -Path $pat -ErrorAction SilentlyContinue |
                  Sort-Object { [int](($_.Directory.Name) -replace '\D', '') } -Descending)
        foreach ($h in $hits) { [void]$cands.Add($h.FullName) }
    }
    $tried = @{}
    foreach ($c in $cands) {
        $k = $c.ToLowerInvariant()
        if ($tried.ContainsKey($k)) { continue }
        $tried[$k] = 1
        if (Test-PythonExe $c) { return (Resolve-Path -LiteralPath $c).ProviderPath }
    }
    return $null
}

function Find-Adb {
    $c = Get-Command adb.exe -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($c -and $c.Source) {
        $r = Invoke-Native $c.Source @('version') 20
        if ($r.ExitCode -eq 0) { return $c.Source }
    }
    if ($env:LOCALAPPDATA) {
        $pat = Join-Path $env:LOCALAPPDATA 'Microsoft\WinGet\Packages\Google.PlatformTools*\platform-tools\adb.exe'
        foreach ($h in @(Get-ChildItem -Path $pat -ErrorAction SilentlyContinue | Sort-Object FullName -Descending)) {
            $r = Invoke-Native $h.FullName @('version') 20
            if ($r.ExitCode -eq 0) { return $h.FullName }
        }
    }
    return $null
}

function Get-ClaudeConfigCandidates {
    $list = New-Object System.Collections.ArrayList
    if ($env:APPDATA) { [void]$list.Add((Join-Path $env:APPDATA 'Claude\claude_desktop_config.json')) }
    if ($env:LOCALAPPDATA) {
        $pk = Join-Path $env:LOCALAPPDATA 'Packages'
        if (Test-Path -LiteralPath $pk) {
            foreach ($d in @(Get-ChildItem -LiteralPath $pk -Directory -Filter 'Claude_*' -ErrorAction SilentlyContinue)) {
                [void]$list.Add((Join-Path $d.FullName 'LocalCache\Roaming\Claude\claude_desktop_config.json'))
            }
        }
    }
    return $list.ToArray()
}

function Write-Utf8NoBom([string]$Path, [string]$Text) {
    [System.IO.File]::WriteAllText($Path, $Text, (New-Object System.Text.UTF8Encoding($false)))
}

# ---------------------------------------------------------------------------
# Esecuzione principale
# ---------------------------------------------------------------------------

$summary = New-Object System.Collections.ArrayList
$backups = New-Object System.Collections.ArrayList
$configsDone = New-Object System.Collections.ArrayList
$testFailures = 0

try {
    Write-Host ''
    Write-Host '=== Installazione server MCP "adb-plancia" per Claude Desktop ===' -ForegroundColor Cyan

    $ws = $env:ADB_WORKSPACE
    if ([string]::IsNullOrWhiteSpace($ws)) { $ws = 'C:\Plancia_ADB' }
    $ws = [System.IO.Path]::GetFullPath($ws.Trim())
    if ($ws.Length -gt 3) { $ws = $ws.TrimEnd('\') }
    $stamp = Get-Date -Format 'yyyyMMdd_HHmmss'

    # ---- 1. Prerequisiti -------------------------------------------------
    Write-Step '[1/4] Prerequisiti: Python 3 e Android Platform-Tools (adb)'
    Update-SessionPath
    $py = Find-Python
    $adb = Find-Adb
    if ($py) { Write-Ok ('Python trovato: ' + $py) } else { Write-Warn 'Python 3 (reale, non alias WindowsApps) non trovato.' }
    if ($adb) { Write-Ok ('adb trovato: ' + $adb) } else { Write-Warn 'adb non trovato.' }

    if ((-not $py) -or (-not $adb)) {
        $winget = Assert-Winget
        Write-Ok ('winget disponibile: ' + $winget)
    }

    if (-not $py) {
        foreach ($id in @('Python.Python.3.12', 'Python.Python.3.13')) {
            Write-Note ('Installo ' + $id + ' con winget (può richiedere qualche minuto)...')
            $code = Invoke-Console $winget @('install', '--id', $id, '-e', '--source', 'winget',
                                             '--accept-package-agreements', '--accept-source-agreements')
            Update-SessionPath
            $py = Find-Python
            if ($py) { break }
            Write-Warn ('Installazione di ' + $id + ' non riuscita o Python non rilevato (codice ' + $code + ').')
        }
        if (-not $py) {
            Write-Host '    Installa Python 3 manualmente da https://www.python.org/downloads/windows/ e rilancia lo script.' -ForegroundColor Yellow
            Stop-Setup 'Python 3 non disponibile dopo l''installazione automatica.' 3
        }
        Write-Ok ('Python installato: ' + $py)
    }
    $pyVer = (Invoke-Native $py @('--version') 20)
    $pyVerText = (($pyVer.StdOut + ' ' + $pyVer.StdErr).Trim())

    if (-not $adb) {
        Write-Note 'Installo Google.PlatformTools con winget...'
        $args1 = @('install', '--id', 'Google.PlatformTools', '-e', '--source', 'winget',
                   '--accept-package-agreements', '--accept-source-agreements')
        $code = Invoke-Console $winget $args1
        Update-SessionPath
        $adb = Find-Adb
        if (-not $adb) {
            Write-Warn ('Primo tentativo senza esito (codice ' + $code + '): aggiorno le sorgenti winget e riprovo...')
            [void](Invoke-Console $winget @('source', 'update'))
            $code = Invoke-Console $winget $args1
            Update-SessionPath
            $adb = Find-Adb
        }
        if (-not $adb) {
            Write-Host '    Scarica Platform-Tools da https://developer.android.com/tools/releases/platform-tools , estrai e aggiungi la cartella al PATH.' -ForegroundColor Yellow
            Stop-Setup 'adb non disponibile dopo l''installazione automatica.' 4
        }
        Write-Ok ('adb installato: ' + $adb)
    }

    # ---- 2. Cartella e script Python ------------------------------------
    Write-Step ('[2/4] Cartella di lavoro e adb_mcp.py in ' + $ws)
    if (-not (Test-Path -LiteralPath $ws)) {
        New-Item -ItemType Directory -Path $ws -Force | Out-Null
        Write-Ok ('Creata cartella ' + $ws)
    } else {
        Write-Ok ('Cartella già presente: ' + $ws)
    }
    $mcpPath = Join-Path $ws 'adb_mcp.py'
    $newCode = (($AdbMcpCode -replace "`r`n", "`n").TrimEnd("`n")) + "`n"
    $writeIt = $true
    if (Test-Path -LiteralPath $mcpPath) {
        $old = [System.IO.File]::ReadAllText($mcpPath, (New-Object System.Text.UTF8Encoding($false)))
        $old = ($old -replace "`r`n", "`n")
        if ($old -ceq $newCode) {
            $writeIt = $false
            Write-Ok 'adb_mcp.py già aggiornato (nessuna modifica, nessun backup necessario).'
        } else {
            $bak = $mcpPath + '.' + $stamp + '.bak'
            Copy-Item -LiteralPath $mcpPath -Destination $bak -Force
            [void]$backups.Add($bak)
            Write-Ok ('Backup del vecchio script: ' + $bak)
        }
    }
    if ($writeIt) {
        Write-Utf8NoBom $mcpPath $newCode
        Write-Ok ('Scritto ' + $mcpPath + ' (UTF-8 senza BOM)')
    }
    $helperPath = Join-Path $env:TEMP 'adb_mcp_cfg_helper.py'
    $driverPath = Join-Path $env:TEMP 'adb_mcp_selftest.py'
    Write-Utf8NoBom $helperPath ((($CfgHelperCode -replace "`r`n", "`n").TrimEnd("`n")) + "`n")
    Write-Utf8NoBom $driverPath ((($SelfTestCode -replace "`r`n", "`n").TrimEnd("`n")) + "`n")

    # ---- 3. Configurazione di Claude Desktop ----------------------------
    Write-Step '[3/4] Configurazione di claude_desktop_config.json'
    if (Get-Process -Name 'claude' -ErrorAction SilentlyContinue) {
        Write-Warn 'Claude Desktop risulta in esecuzione: chiudilo completamente (anche dall''icona nell''area di notifica) prima di riaprirlo.'
    }
    $cands = @(Get-ClaudeConfigCandidates)
    $existing = @($cands | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf })
    $targets = @()
    if ($existing.Count -eq 0) {
        $classic = Join-Path $env:APPDATA 'Claude\claude_desktop_config.json'
        $chosen = $classic
        if (-not (Test-Path -LiteralPath (Split-Path $classic -Parent))) {
            foreach ($c in $cands) {
                if ($c -ne $classic -and (Test-Path -LiteralPath (Split-Path $c -Parent))) { $chosen = $c; break }
            }
        }
        Write-Note ('Nessun file di configurazione esistente: lo creo in ' + $chosen)
        $targets = @($chosen)
    } elseif ($existing.Count -eq 1) {
        Write-Ok ('Trovato: ' + $existing[0])
        $targets = @($existing[0])
    } else {
        $sorted = @($existing | Sort-Object { (Get-Item -LiteralPath $_).LastWriteTime } -Descending)
        Write-Warn 'Trovate PIÙ configurazioni di Claude Desktop:'
        foreach ($f in $sorted) {
            Write-Host ('       - ' + $f + '   (modificato: ' + (Get-Item -LiteralPath $f).LastWriteTime + ')')
        }
        $ans = ''
        try { $ans = Read-Host '    INVIO = aggiorna solo la più recente | T = aggiorna tutte | N = annulla' } catch { $ans = '' }
        $ans = ([string]$ans).Trim().ToUpperInvariant()
        if ($ans -eq 'N') { Stop-Setup 'Operazione annullata dall''utente.' 5 }
        if ($ans -eq 'T') { $targets = $sorted } else { $targets = @($sorted[0]) }
    }

    foreach ($cfg in $targets) {
        $cfgDir = Split-Path $cfg -Parent
        if (-not (Test-Path -LiteralPath $cfgDir)) { New-Item -ItemType Directory -Path $cfgDir -Force | Out-Null }
        $r = Invoke-Native $py @('-I', '-X', 'utf8', $helperPath, 'update', $cfg, $py, $mcpPath, $ws) 60
        if ($r.ExitCode -eq 2) {
            Write-Fail ('Il file ' + $cfg + ' contiene JSON NON valido: non lo modifico.')
            Write-Host ('    ' + (($r.StdOut + $r.StdErr).Trim())) -ForegroundColor Yellow
            Write-Host '    Correggi o rinomina il file (o ripristina un backup) e rilancia lo script.' -ForegroundColor Yellow
            Stop-Setup ('JSON corrotto in ' + $cfg) 6
        }
        if ($r.ExitCode -ne 0) {
            Stop-Setup ('Aggiornamento di ' + $cfg + ' fallito: ' + (($r.StdOut + ' ' + $r.StdErr).Trim())) 7
        }
        $status = ''
        foreach ($line in ($r.StdOut -split "`r?`n")) {
            if ($line -like 'STATUS=*') { $status = $line.Substring(7) }
            if ($line -like 'BACKUP=*') { [void]$backups.Add($line.Substring(7)); Write-Ok ('Backup config: ' + $line.Substring(7)) }
            if ($line -like 'OTHER_SERVERS=*') {
                $o = $line.Substring(14)
                if ($o) { Write-Ok ('Altri server MCP preservati: ' + $o) }
            }
        }
        switch ($status) {
            'UNCHANGED' { Write-Ok ('Voce "adb-plancia" già corretta in ' + $cfg) }
            'UPDATED'   { Write-Ok ('Voce "adb-plancia" aggiunta/aggiornata in ' + $cfg) }
            'CREATED'   { Write-Ok ('Creato ' + $cfg + ' con la voce "adb-plancia"') }
            default     { Write-Warn ('Esito config non riconosciuto per ' + $cfg) }
        }
        [void]$configsDone.Add($cfg)
    }

    # ---- 4. Verifiche ---------------------------------------------------
    Write-Step '[4/4] Verifiche automatiche'
    $r = Invoke-Native $py @('-I', '-m', 'py_compile', $mcpPath) 60
    if ($r.ExitCode -eq 0) { Write-Ok 'py_compile adb_mcp.py: sintassi corretta' }
    else { Write-Fail ('py_compile fallito: ' + (($r.StdOut + ' ' + $r.StdErr).Trim())); $testFailures++ }

    Write-Note 'Avvio il demone ADB (adb start-server)...'
    $r = Invoke-Native $adb @('start-server') 60
    if ($r.ExitCode -eq 0) { Write-Ok 'Demone ADB avviato' }
    else { Write-Warn ('adb start-server non riuscito (' + (($r.StdOut + ' ' + $r.StdErr).Trim()) + '): se il firewall chiede il permesso, consentilo e riprova.') }

    Write-Note 'Test JSON-RPC reale su stdio (initialize, tools/list, adb_devices, test di sicurezza)...'
    $r = Invoke-Native $py @('-I', '-X', 'utf8', $driverPath, $py, $mcpPath, $ws) 180
    foreach ($line in ($r.StdOut -split "`r?`n")) {
        if (-not $line.Trim()) { continue }
        if ($line.StartsWith('PASS')) { Write-Host ('    ' + $line) -ForegroundColor Green }
        elseif ($line.StartsWith('FAIL')) { Write-Host ('    ' + $line) -ForegroundColor Red; $testFailures++ }
        else { Write-Host ('    ' + $line) }
    }
    if ($r.ExitCode -ne 0 -and $testFailures -eq 0) { $testFailures++; Write-Fail ('Il test JSON-RPC è terminato con codice ' + $r.ExitCode + ' ' + $r.StdErr) }

    Write-Note 'PROVA CONFERMA: si apre una seconda finestra, rispondi y (tempo massimo 3 minuti)...'
    $r = Invoke-Native $py @('-I', '-X', 'utf8', $mcpPath, '--test-conferma') 200
    if ($r.StdOut -match 'FINESTRA=OK') { Write-Ok 'Finestra di conferma y/n funzionante' }
    else { Write-Fail ('Finestra di conferma non verificata (nessuna y ricevuta) ' + $r.StdErr.Trim()); $testFailures++ }

    foreach ($cfg in $configsDone) {
        $r = Invoke-Native $py @('-I', '-X', 'utf8', $helperPath, 'verify', $cfg, $py, $mcpPath, $ws) 60
        if ($r.ExitCode -eq 0) { Write-Ok ('Config valida, senza BOM: ' + $cfg) }
        else { Write-Fail ('Verifica config fallita per ' + $cfg + ': ' + (($r.StdOut + ' ' + $r.StdErr).Trim())); $testFailures++ }
    }

    # ---- Riepilogo ------------------------------------------------------
    Write-Host ''
    Write-Host '=============================== RIEPILOGO ===============================' -ForegroundColor Cyan
    Write-Host ('  python.exe : ' + $py + '  (' + $pyVerText + ')')
    Write-Host ('  adb.exe    : ' + $adb)
    Write-Host ('  workspace  : ' + $ws)
    Write-Host ('  adb_mcp.py : ' + $mcpPath)
    foreach ($c in $configsDone) { Write-Host ('  config     : ' + $c) }
    if ($backups.Count -eq 0) { Write-Host '  backup     : nessuno (nessuna modifica a file esistenti)' }
    foreach ($b in $backups) { Write-Host ('  backup     : ' + $b) }
    if ($testFailures -eq 0) { Write-Host '  test       : TUTTI SUPERATI' -ForegroundColor Green }
    else { Write-Host ('  test       : ' + $testFailures + ' FALLITI (vedi sopra)') -ForegroundColor Red; $script:ExitCode = 8 }
    Write-Host ''
    Write-Host 'PROSSIMI PASSI' -ForegroundColor Cyan
    Write-Host '  1. Chiudi COMPLETAMENTE Claude Desktop, anche dall''icona nell''area di notifica (system tray), poi riaprilo.'
    Write-Host '  2. Sulla radio abilita il debug ADB di rete (porta 5555), poi in Claude: "collegati alla radio 192.168.x.x".'
    Write-Host '  3. Per lavorare senza interventi: nei connettori di Claude Desktop metti i tool adb-plancia su'
    Write-Host '     "Consenti sempre". La conferma y/n dei comandi distruttivi resta, la fa il server.'
} catch {
    Write-Host ''
    Write-Fail ($_.Exception.Message)
    if ($script:ExitCode -eq 0) { $script:ExitCode = 1 }
}

exit $script:ExitCode
