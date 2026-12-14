@echo off
setlocal DisableDelayedExpansion
cd /d "%~dp0" || exit /b 1
set "CRAFTOV_TOURNAMENT_ROSTER="
set "CRAFTOV_BRIDGE_FILE="
set "CRAFTOV_FORWARDING_FILE="
set "CRAFTOV_PUBLIC_DIR="
set "CRAFTOV_AUTH=local"
set "CRAFTOV_PORT=26142"
set "CRAFTOV_PACK_PORT=26211"
set "CRAFTOV_WAIT_SECONDS=5"
set "CRAFTOV_CONTENT=%CD%\content"
set "CRAFTOV_PACK_FILE=%CD%\craftov.zip"
set "CRAFTOV_OPTS=-Djava.awt.headless=true"
call bin\craftov.bat
exit /b %ERRORLEVEL%
