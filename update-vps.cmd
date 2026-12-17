@echo off
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\update-vps.ps1" %*
pause
