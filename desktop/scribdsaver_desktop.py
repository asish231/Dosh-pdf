#!/usr/bin/env python3
"""Scribd Saver — Desktop. Scribd AND Studocu -> PDF.

A real app: clean minimal UI, visible Chrome, one-click Cloudflare pass.
Built for a lawyer who just wants her documents.

- No arguments : opens the app window.
- --cli <url>   : terminal mode (for testing / power users).

Scribd  : drives the proven scribd-downloader.py engine (same file, this folder).
Studocu : the engine verified live (all 35 pages of a real document captured).
"""
import base64
import io
import os
import re
import subprocess
import sys
import threading
import time

THIS_DIR = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(THIS_DIR, "scribd-downloader.py")
PROFILE = os.path.join(os.environ.get("TEMP", "/tmp"), "scribdsaver-studocu-profile")

SCRIBD_PATH = re.compile(
    r"^/(?:mobile/)?(?:document|doc|presentation|embeds|fullscreen|read-document)/(\d+)",
    re.IGNORECASE,
)
STUDOCU_PATH = re.compile(
    r"^/(?:[a-z]{2}(?:-[a-z]{2})?/|row/)?(?:document|documento|dokument|tai-lieu|dokumen)"
    r"/(?:[^/]+/)*?([^/]+)/(\d+)/?$",
    re.IGNORECASE,
)
STUDOCU_DOMAINS = ("studocu.com", "studocu.vn", "studocu.id")


def detect_site(url):
    url = (url or "").strip()
    if not url:
        return None, None
    if "://" not in url:
        url = "https://" + url
    from urllib.parse import urlparse
    try:
        parsed = urlparse(url.replace(" ", "%20"))
    except ValueError:
        return None, None
    host = (parsed.hostname or "").lower().rstrip(".")
    if host == "scribd.com" or host.endswith(".scribd.com"):
        if SCRIBD_PATH.match(parsed.path or ""):
            return "scribd", url
        return None, None
    for d in STUDOCU_DOMAINS:
        if host == d or host.endswith("." + d):
            if STUDOCU_PATH.match(parsed.path or ""):
                return "studocu", "https://" + host + (parsed.path or "")
            return None, None
    return None, None


# --------------------------------------------------------------------- Scribd

def download_scribd(url, out_dir, log, done):
    try:
        log("Opening Scribd document (visible Chrome)…")
        frozen = getattr(sys, "frozen", False)
        if frozen:
            import tempfile
            log_path = os.path.join(
                tempfile.gettempdir(), f"scribd-engine-{int(time.time())}.log"
            )
            cmd = [sys.executable, "--scribd-worker", "--worker-log", log_path,
                   url, "--format", "pdf", "-o", out_dir]
        else:
            log_path = None
            cmd = [sys.executable, SCRIPT, url, "--format", "pdf", "-o", out_dir]
        proc = subprocess.run(cmd, capture_output=True, text=True, timeout=900)
        out = ""
        if frozen and log_path and os.path.exists(log_path):
            try:
                with open(log_path, encoding="utf-8", errors="replace") as fh:
                    out = fh.read()
            except Exception:
                pass
        else:
            out = (proc.stdout or "") + (proc.stderr or "")
        for line in out.strip().splitlines()[-6:]:
            log("   " + line)
        m = re.search(r"PDF saved successfully to: (.+)", out)
        if proc.returncode == 0 and m:
            done(m.group(1).strip(), None)
        else:
            done(None, "Scribd download failed — check the link and internet.")
    except Exception as e:
        done(None, f"Scribd error: {e}")


# -------------------------------------------------------------------- Studocu

LOAD_JS = """
var wrappers = document.querySelectorAll('#page-container > [data-page-index]');
var wrapper = wrappers[arguments[0]];
if (!wrapper) return {exists: false, loaded: false};
try { wrapper.scrollIntoView({block: 'center'}); } catch (e) {}
var content = wrapper.querySelector('.pc');
if (!content) {
  var blurred = false;
  var imgs = wrapper.querySelectorAll('img');
  for (var j = 0; j < imgs.length; j++) {
    if ((imgs[j].src || '').indexOf('/blurred/') >= 0) { blurred = true; break; }
  }
  return {exists: true, loaded: false, locked: blurred};
}
var imgs2 = content.querySelectorAll('img');
var allDone = true;
for (var k = 0; k < imgs2.length; k++) { if (!imgs2[k].complete) { allDone = false; break; } }
var fonts = (document.fonts && document.fonts.status === 'loaded');
return {exists: true, loaded: allDone && fonts};
"""

PREPARE_JS = """
var old = document.getElementById('sdl-style'); if (old) old.remove();
var style = document.createElement('style'); style.id = 'sdl-style';
style.textContent =
  '#sdl-root{position:absolute;left:-100000px;top:0;}' +
  '#sdl-root .sdl-page{position:relative;overflow:hidden;background:#fff;}' +
  '#sdl-root .sdl-page > .pf{position:absolute!important;top:0;left:0;' +
  'margin:0!important;box-shadow:none!important;transform-origin:0 0;}' +
  '@media print{html,body{margin:0!important;padding:0!important;background:#fff!important;' +
  'height:auto!important;overflow:visible!important;}html > *:not(head):not(body),' +
  'body > *:not(#sdl-root){display:none!important;}#sdl-root{position:static!important;}' +
  '#sdl-root .sdl-page{display:none!important;}' +
  '#sdl-root .sdl-page[data-sdl-target]{display:block!important;}}';
document.head.appendChild(style);
if (!document.getElementById('sdl-root')) {
  var root = document.createElement('div'); root.id = 'sdl-root';
  root.className = 'p2hv'; document.body.appendChild(root);
}
return true;
"""

CLONE_JS = """
var wrappers = document.querySelectorAll('#page-container > [data-page-index]');
var wrapper = wrappers[arguments[0]];
var page = wrapper && wrapper.querySelector('.pf');
var root = document.getElementById('sdl-root');
if (!page || !root) return null;
var scale = 4 / 3;
var width = page.offsetWidth, height = page.offsetHeight;
if (!width || !height) return null;
var box = document.createElement('div');
box.className = 'sdl-page'; box.id = 'sdl-page-' + arguments[1];
box.style.width = Math.ceil(width * scale) + 'px';
box.style.height = Math.ceil(height * scale) + 'px';
var copy = page.cloneNode(true);
copy.style.transform = 'scale(' + scale + ')';
box.appendChild(copy); root.appendChild(box);
return {w: Math.ceil(width * scale), h: Math.ceil(height * scale)};
"""

CLONE_READY_JS = """
var box = document.getElementById('sdl-page-' + arguments[0]);
if (!box) return false;
var imgs = box.querySelectorAll('img');
for (var i = 0; i < imgs.length; i++) { if (!imgs[i].complete) return false; }
return true;
"""

ISOLATE_JS = """
var box = document.getElementById('sdl-page-' + arguments[0]);
if (!box) return null;
var all = document.querySelectorAll('#sdl-root [data-sdl-target]');
for (var i = 0; i < all.length; i++) { all[i].removeAttribute('data-sdl-target'); }
box.setAttribute('data-sdl-target', 'true');
var width = parseInt(box.style.width, 10);
var height = parseInt(box.style.height, 10);
var old = document.getElementById('sdl-page-size');
if (old) old.remove();
var style = document.createElement('style'); style.id = 'sdl-page-size';
style.textContent = '@page { size: ' + width + 'px ' + height + 'px; margin: 0; }';
document.head.appendChild(style);
return {width: width, height: height};
"""

REMOVE_JS = """
var el = document.getElementById('sdl-page-' + arguments[0]);
if (el) el.remove();
return true;
"""


def download_studocu(url, out_dir, log, done):
    driver = None
    try:
        from selenium import webdriver
        from selenium.webdriver.chrome.options import Options
        from pypdf import PdfReader, PdfWriter

        opts = Options()
        opts.add_argument("--user-data-dir=" + PROFILE)
        opts.add_argument("--window-size=1400,1900")
        opts.add_argument("--disable-blink-features=AutomationControlled")
        opts.add_experimental_option("excludeSwitches", ["enable-automation"])
        opts.add_experimental_option("useAutomationExtension", False)
        driver = webdriver.Chrome(options=opts)
        log("Opening Studocu document…")
        driver.get(url)
        log("If a Cloudflare check appears, just click it once.")
        deadline = time.time() + 600
        while time.time() < deadline:
            try:
                title = (driver.title or "").lower()
                if "just a moment" in title or "checking" in title:
                    time.sleep(1)
                    continue
                n = driver.execute_script(
                    "return document.querySelectorAll('#page-container > [data-page-index]').length"
                )
                if n and int(n) > 0:
                    break
            except Exception:
                pass
            time.sleep(1)
        else:
            done(None, "Document never appeared — check the link.")
            return

        total = int(driver.execute_script(
            "return document.querySelectorAll('#page-container > [data-page-index]').length"
        ))
        log(f"Viewer is up: {total} pages.")

        driver.execute_script(PREPARE_JS)
        writer = PdfWriter()
        captured = locked = 0
        for idx in range(total):
            deadline = time.time() + 8
            state = None
            while True:
                state = driver.execute_script(LOAD_JS, idx)
                if not state or state.get("loaded") or state.get("locked") \
                        or not state.get("exists", True) or time.time() > deadline:
                    break
                time.sleep(0.25)
            if not state or not state.get("loaded"):
                locked += 1
                log(f"   page {idx + 1}/{total}: not available — skipped")
                continue
            size = driver.execute_script(CLONE_JS, idx, idx + 1)
            if not size:
                locked += 1
                continue
            ready = time.time() + 15
            while not driver.execute_script(CLONE_READY_JS, idx + 1) and time.time() < ready:
                time.sleep(0.15)
            box = driver.execute_script(ISOLATE_JS, idx + 1)
            if not box:
                locked += 1
                continue
            driver.execute_cdp_cmd("Emulation.setEmulatedMedia", {"media": "print"})
            result = driver.execute_cdp_cmd("Page.printToPDF", {
                "landscape": False, "displayHeaderFooter": False,
                "printBackground": True, "scale": 1,
                "paperWidth": box["width"] / 96.0, "paperHeight": box["height"] / 96.0,
                "marginTop": 0, "marginBottom": 0, "marginLeft": 0, "marginRight": 0,
                "preferCSSPageSize": True, "pageRanges": "1",
                "transferMode": "ReturnAsBase64",
            })
            driver.execute_cdp_cmd("Emulation.setEmulatedMedia", {"media": ""})
            driver.execute_script(REMOVE_JS, idx + 1)
            reader = PdfReader(io.BytesIO(base64.b64decode(result["data"])))
            for p in reader.pages:
                writer.add_page(p)
            captured += 1
            log(f"   page {idx + 1}/{total}: captured")

        if captured == 0:
            done(None, "No pages were available to capture.")
            return
        name = re.sub(r'[<>:"/\\|?*\x00-\x1f]', "_",
                      (url.rstrip("/").split("/")[-2] if url.count("/") > 4 else "studocu"))
        if not name or name.isdigit():
            name = "studocu_document"
        out_path = os.path.join(out_dir, name + ".pdf")
        n = 1
        while os.path.exists(out_path):
            out_path = os.path.join(out_dir, f"{name} ({n}).pdf")
            n += 1
        with open(out_path, "wb") as fh:
            writer.write(fh)
        done(out_path, None)
    except Exception as e:
        done(None, f"Studocu error: {e}")
    finally:
        try:
            if driver:
                driver.quit()
        except Exception:
            pass


# ------------------------------------------------------------------ launcher

def start_download(url, out_dir, log, done):
    site, fixed = detect_site(url)
    if site is None:
        done(None, "That link isn't a Scribd or Studocu document link.")
        return
    threading.Thread(
        target=(download_scribd if site == "scribd" else download_studocu),
        args=(fixed, out_dir, log, done), daemon=True,
    ).start()


def cli():
    import argparse
    ap = argparse.ArgumentParser()
    ap.add_argument("--cli", metavar="URL")
    ap.add_argument("--out", default=os.path.join(os.path.expanduser("~"), "Downloads"))
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    lock = threading.Event()

    def log(m):
        print(m, flush=True)

    def done(path, err):
        if err:
            print("ERROR:", err, flush=True)
        else:
            print("SAVED:", path, flush=True)
        lock.set()

    start_download(a.cli, a.out, log, done)
    lock.wait()


# -------------------------------------------------------------------- the app

def _worker_main():
    args = sys.argv[2:]
    log_path = None
    rest = []
    i = 0
    while i < len(args):
        if args[i] == "--worker-log" and i + 1 < len(args):
            log_path = args[i + 1]
            i += 2
        else:
            rest.append(args[i])
            i += 1
    if log_path:
        try:
            fh = open(log_path, "w", encoding="utf-8")
            sys.stdout = fh
            sys.stderr = fh
        except Exception:
            pass
    sys.argv = ["scribd-downloader.py"] + rest
    import runpy
    try:
        runpy.run_path(SCRIPT, run_name="__main__")
    except SystemExit:
        pass


def gui():
    """Polished, minimal app window — WCAG-contrast, clear states, clean grid."""
    import tkinter as tk
    from tkinter import filedialog

    # --- Palette: near-black bg, white text, yellow accent, clear status colors
    BG     = "#0E0E10"
    CARD   = "#1A1A1D"
    CARD2  = "#161618"
    BORDER = "#2A2A2E"
    TXT    = "#FFFFFF"
    TXT2   = "#B0B0B8"
    MUTED  = "#6E6E74"
    ACC    = "#FFD84D"
    ACC_DIM= "#C4A030"
    ON_ACC = "#0A0A0A"
    OK     = "#5CBF60"
    ERR    = "#F06260"

    root = tk.Tk()
    root.title("Scribd Saver")
    root.geometry("680x560")
    root.configure(bg=BG)
    root.minsize(560, 480)

    # ===================== HEADER =====================
    header = tk.Frame(root, bg=BG)
    header.pack(fill="x", padx=32, pady=(28, 0))

    tk.Label(header, text="✦", font=("Helvetica", 30, "bold"),
             bg=BG, fg=ACC).pack(side="left")

    title_box = tk.Frame(header, bg=BG)
    title_box.pack(side="left", padx=(10, 0))
    tk.Label(title_box, text="Scribd Saver", font=("Helvetica", 22, "bold"),
             bg=BG, fg=TXT).pack(anchor="w")
    tk.Label(title_box, text="Scribd & Studocu → PDF", font=("Helvetica", 11),
             bg=BG, fg=TXT2).pack(anchor="w")

    # ===================== INPUT =====================
    input_card = tk.Frame(root, bg=CARD, bd=1, relief="solid")
    input_card.pack(fill="x", padx=32, pady=(20, 0))

    entry = tk.Entry(input_card, font=("Helvetica", 14),
                     bg=CARD, fg=TXT, insertbackground=TXT,
                     relief="flat", justify="center")
    entry.pack(fill="x", padx=14, pady=12, ipady=8)
    entry.insert(0, "")
    entry.focus_set()

    # Placeholder behaviour
    placeholder = "  Paste a Scribd or Studocu link here…"
    entry_has_text = {"v": False}

    def on_focus_in(e):
        if not entry_has_text["v"] and entry.get().strip() == placeholder.strip():
            entry.delete(0, "end")
            entry.config(fg=TXT)
            entry_has_text["v"] = True

    def on_focus_out(e):
        if not entry.get().strip():
            entry.insert(0, placeholder)
            entry.config(fg=MUTED)
            entry_has_text["v"] = False

    entry.bind("<FocusIn>", on_focus_in)
    entry.bind("<FocusOut>", on_focus_out)
    on_focus_out(None)

    # ===================== BUTTONS =====================
    btn_bar = tk.Frame(root, bg=BG)
    btn_bar.pack(fill="x", padx=32, pady=(16, 0))

    go = tk.Button(
        btn_bar, text="⬇  Download PDF",
        font=("Helvetica", 13, "bold"),
        bg=ACC, fg=ON_ACC,
        activebackground="#E8C43E", activeforeground=ON_ACC,
        relief="flat", padx=28, pady=8, cursor="hand2",
        bd=0, highlightthickness=0,
    )
    go.pack(side="left", fill="x", expand=True)

    folder_btn = tk.Button(
        btn_bar, text="📁",
        font=("Helvetica", 14),
        bg=CARD, fg=TXT2,
        activebackground=BORDER, activeforeground=TXT,
        relief="flat", padx=12, pady=10, cursor="hand2",
        bd=0, highlightthickness=0,
    )
    folder_btn.pack(side="left", padx=(8, 0))

    # ===================== SAVE LOCATION =====================
    out_dir = {"path": os.path.join(os.path.expanduser("~"), "Downloads")}

    folder_lbl = tk.Label(
        root, text="  Saving to:  " + out_dir["path"],
        bg=BG, fg=MUTED, font=("Helvetica", 10), anchor="w",
    )
    folder_lbl.pack(fill="x", padx=36, pady=(10, 0))

    # ===================== PROGRESS =====================
    progress_frame = tk.Frame(root, bg=BG)
    progress_frame.pack(fill="x", padx=32, pady=(16, 0))

    status_lbl = tk.Label(progress_frame, text="",
                          bg=BG, fg=TXT2, font=("Helvetica", 12, "bold"),
                          anchor="w")
    status_lbl.pack(fill="x")

    bar_bg = tk.Frame(progress_frame, bg=CARD2, height=4)
    bar_bg.pack(fill="x", pady=(6, 0))
    bar = tk.Frame(bar_bg, bg=ACC, height=4)
    bar.place(x=0, y=0, relwidth=0, height=4)

    def set_progress(pct):
        if pct < 0:
            bar.place_forget()
        else:
            bar.place(x=0, y=0, relwidth=min(pct / 100.0, 1.0), height=4)

    def set_status(text, color=TXT2):
        status_lbl.config(text=text, fg=color)

    # ===================== LOG =====================
    log_box = tk.Text(
        root, bg=CARD2, fg=TXT2,
        font=("Menlo", 10),
        relief="flat", state="disabled", wrap="word",
        padx=16, pady=12, bd=0, highlightthickness=0,
    )
    log_box.pack(fill="both", expand=True, padx=32, pady=(12, 8))

    log_tags = {
        "ok":   {"foreground": OK},
        "err":  {"foreground": ERR},
        "info": {"foreground": TXT2},
        "acc":  {"foreground": ACC},
    }
    for tag, cfg in log_tags.items():
        log_box.tag_configure(tag, **cfg)

    def log(msg, tag="info"):
        log_box.config(state="normal")
        log_box.insert("end", msg + "\n", tag)
        log_box.see("end")
        log_box.config(state="disabled")

    # ===================== ACTIONS =====================
    def pick_folder():
        p = filedialog.askdirectory(initialdir=out_dir["path"])
        if p:
            out_dir["path"] = p
            folder_lbl.config(text="  Saving to:  " + p)

    folder_btn.config(command=pick_folder)

    def open_folder():
        import platform
        p = out_dir["path"]
        if platform.system() == "Windows":
            os.startfile(p)  # noqa
        elif platform.system() == "Darwin":
            subprocess.Popen(["open", p])
        else:
            subprocess.Popen(["xdg-open", p])

    def on_go():
        url = entry.get().strip()
        if not url or url == placeholder.strip():
            log("✗ Paste a link first.", "err")
            set_status("Paste a link above, then click Download.", ERR)
            return

        site, _ = detect_site(url)
        if site is None:
            log("✗ Not a Scribd or Studocu document link.", "err")
            set_status("Unrecognised link — only Scribd and Studocu are supported.", ERR)
            return

        go.config(state="disabled", text="⏳  Downloading…", bg=CARD, fg=MUTED)
        set_status(f"Downloading {site} document…", ACC)
        set_progress(10)
        log(f"→ Starting {site} download…", "acc")

        def done(path, err):
            def _finish():
                go.config(state="normal", text="⬇  Download PDF", bg=ACC, fg=ON_ACC)
                if err:
                    log(f"✗ {err}", "err")
                    set_status(err, ERR)
                    set_progress(-1)
                else:
                    log(f"✓ Saved: {path}", "ok")
                    set_status(f"Saved to {os.path.basename(path)}  ✓  Click 📁 to open", OK)
                    set_progress(100)
                    open_folder()
            root.after(0, _finish)

        start_download(url, out_dir["path"], log, done)

    go.config(command=on_go)
    root.bind("<Return>", lambda e: on_go())

    # ===================== FOOTER =====================
    tk.Label(root, text="Scribd Saver — saves Scribd & Studocu documents as PDF",
             bg=BG, fg=MUTED, font=("Helvetica", 9)).pack(side="bottom", pady=(4, 10))

    root.mainloop()


if __name__ == "__main__":
    if getattr(sys, "frozen", False):
        import multiprocessing
        multiprocessing.freeze_support()
        if len(sys.argv) >= 2 and sys.argv[1] == "--scribd-worker":
            _worker_main()
            sys.exit(0)
    if "--cli" in sys.argv:
        cli()
    else:
        gui()
