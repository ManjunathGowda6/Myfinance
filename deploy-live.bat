@echo off
echo ====================================================
echo  25/15/50/10 Finance Rule Manager - Live GitHub Sync
echo ====================================================
echo 1) Push changes once to GitHub
echo 2) Start Live Watch Mode (auto-push on file save)
set /p choice="Choose (1 or 2): "
if "%choice%"=="2" (
    powershell -ExecutionPolicy Bypass -File "%~dp0deploy.ps1" -Watch
) else (
    set /p msg="Commit message (leave blank for timestamp): "
    powershell -ExecutionPolicy Bypass -File "%~dp0deploy.ps1" "%msg%"
)
pause
