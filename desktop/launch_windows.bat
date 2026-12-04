@echo off
setlocal
chcp 65001 >nul
title YT Downloader
set "PYTHONUTF8=1"
set "PYTHONIOENCODING=utf-8"

set "APP_DIR=%~dp0"
if "%APP_DIR:~-1%"=="\" set "APP_DIR=%APP_DIR:~0,-1%"

set "VENV_PY=%APP_DIR%\.venv\Scripts\python.exe"
set "ENTRY=%APP_DIR%\run.py"

if exist "%VENV_PY%" (
    set "PY_CMD=%VENV_PY%"
) else (
    where python >nul 2>&1
    if errorlevel 1 (
        echo [ERROR] Python 3.11+ not found. Create a .venv first:
        echo   python -m venv .venv ^&^& .venv\Scripts\pip install -r requirements.txt
        pause
        exit /b 1
    )
    set "PY_CMD=python"
)

if not exist "%ENTRY%" (
    echo [ERROR] Entry script not found: "%ENTRY%"
    pause
    exit /b 1
)

"%PY_CMD%" "%ENTRY%" %*
set "EXIT_CODE=%ERRORLEVEL%"

if not "%EXIT_CODE%"=="0" (
    echo.
    echo Application exited with code %EXIT_CODE%.
    pause
)

exit /b %EXIT_CODE%
