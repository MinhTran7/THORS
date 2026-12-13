@echo off
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\start-ngrok.ps1" %*
pause
