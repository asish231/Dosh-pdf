@echo off
REM Scribd Saver Desktop — run the app (Windows)
if not exist "%~dp0venv\Scripts\python.exe" (
  echo First run INSTALL-WINDOWS.bat once.
  pause
  goto :eof
)
"%~dp0venv\Scripts\python.exe" "%~dp0scribdsaver_desktop.py"
