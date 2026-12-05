@echo off
setlocal
cd /d "%~dp0"
echo Starting OpenVitals (Haylou Watch 4S)...
python openvitals\server.py
if %ERRORLEVEL% NEQ 0 (
  echo.
  echo [ERROR] OpenVitals stopped with an error.
  pause
)
