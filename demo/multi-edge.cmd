@echo off
REM Demo Multi-Edge : 3 Edge + dossier de scenarios + tableau de bord des actionneurs
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0multi-edge.ps1" %*
pause
