@echo off
REM Scribd Saver Desktop — one-time install (Windows)
REM Needs Python 3.10+ from python.org (tick "Add Python to PATH" during install)
echo === Scribd Saver: one-time setup ===
python -m venv "%~dp0venv"
if errorlevel 1 goto :nopython
call "%~dp0venv\Scripts\activate.bat"
pip install --upgrade pip
pip install -r "%~dp0requirements.txt"
echo.
echo Done! Now double-click RUN-WINDOWS.bat to use the app.
pause
goto :eof

:nopython
echo Python was not found. Install it from https://www.python.org/downloads/
echo and tick "Add Python to PATH", then run this file again.
pause
