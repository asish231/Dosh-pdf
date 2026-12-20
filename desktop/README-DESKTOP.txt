# Scribd Saver — Desktop (Windows & Mac)

Saves Scribd **and** Studocu documents as PDF. A visible Chrome window
opens automatically — if Cloudflare ever shows a check, just click it.

## Windows
1. Install Python once from https://www.python.org/downloads/
   (tick **"Add Python to PATH"** during install). Also have Google Chrome.
2. Double-click **INSTALL-WINDOWS.bat** (one time).
3. Double-click **RUN-WINDOWS.bat** — paste a link → Download PDF.
   Files land in your Downloads folder (or pick another folder in the app).

## Mac
1. Open Terminal in this folder and run once:
   `python3 -m venv venv && ./venv/bin/pip install -r requirements.txt`
2. Run the app: `./venv/bin/python scribdsaver_desktop.py`

## Good to know
- Scribd: documents and presentations, any scribd.com link.
- Studocu: any studocu.com/.vn/.id document link. Pages the site shows
  your browser are captured; if a Cloudflare check appears, click it once.
- A tiny Chrome profile is kept in the system temp folder so repeat
  downloads don't re-trigger checks.
