@echo off
setlocal EnableExtensions
cd /d "%~dp0"
set "PYTHONPATH=%~dp0windows"
set "HOST_ARCH=%PROCESSOR_ARCHITECTURE%"
if /I "%HOST_ARCH%"=="AMD64" set "HOST_ARCH=x64 (x86_64)"
echo [Microduck Companion] Windows %HOST_ARCH% - Starting...

REM 1. Explicit override via MICRODUCK_PYTHON environment variable
if defined MICRODUCK_PYTHON (
  if exist "%MICRODUCK_PYTHON%" (
    "%MICRODUCK_PYTHON%" -m microduck.app %*
    exit /b %ERRORLEVEL%
  )
)

REM 2. Existing project root virtual environment (.venv)
if exist "%~dp0.venv\Scripts\python.exe" (
  call :ensure_deps "%~dp0.venv"
  if errorlevel 1 exit /b 1
  "%~dp0.venv\Scripts\python.exe" -m microduck.app %*
  exit /b %ERRORLEVEL%
)

REM 3. Existing windows\.venv virtual environment
if exist "%~dp0windows\.venv\Scripts\python.exe" (
  call :ensure_deps "%~dp0windows\.venv"
  if errorlevel 1 exit /b 1
  "%~dp0windows\.venv\Scripts\python.exe" -m microduck.app %*
  exit /b %ERRORLEVEL%
)

REM 4. Locate real system Python 3 (ignoring Microsoft Store app-execution stubs)
set "SYS_PY="
where py >nul 2>&1
if %ERRORLEVEL%==0 (
  py -3 -c "import sys; raise SystemExit(0 if sys.version_info >= (3, 9) else 1)" >nul 2>&1
  if not errorlevel 1 (
    set "SYS_PY=py -3"
  )
)

if not defined SYS_PY (
  where python >nul 2>&1
  if %ERRORLEVEL%==0 (
    python -c "import sys; raise SystemExit(0 if sys.version_info >= (3, 9) else 1)" >nul 2>&1
    if not errorlevel 1 (
      set "SYS_PY=python"
    )
  )
)

if not defined SYS_PY (
  echo.
  echo ========================================================================
  echo  [DE] Python 3.11+ wurde auf diesem PC nicht gefunden.
  echo       Bitte installiere Python 3.11 oder neuer von:
  echo         https://www.python.org/downloads/
  echo       WICHTIG: Setze bei der Installation den Haken bei
  echo                "Add python.exe to PATH" und starte Start-Microduck.cmd neu.
  echo.
  echo  [EN] Python 3.11+ was not found on this PC.
  echo       Please install Python 3.11 or newer from:
  echo         https://www.python.org/downloads/
  echo       IMPORTANT: Check "Add python.exe to PATH" during setup,
  echo                  then double-click Start-Microduck.cmd again.
  echo ========================================================================
  echo.
  pause
  exit /b 1
)

REM 5. First-run automatic virtual environment + dependency bootstrap
echo.
echo ========================================================================
echo  Microduck Erststart-Einrichtung / First-Run Setup
echo  Erstelle lokale Python-Umgebung (.venv)...
echo ========================================================================
%SYS_PY% -m venv "%~dp0.venv"
if errorlevel 1 (
  echo.
  echo [WARN] Konnte .venv nicht erstellen - starte direkt mit System-Python...
  %SYS_PY% -m microduck.app %*
  exit /b %ERRORLEVEL%
)

echo  Aktualisiere pip / Upgrading pip...
"%~dp0.venv\Scripts\python.exe" -m pip install --upgrade pip --quiet

call :ensure_deps "%~dp0.venv"
if errorlevel 1 (
  echo.
  echo [WARN] Einige optionale Pakete konnten nicht installiert werden.
  echo        Microduck startet trotzdem im Basismodus...
)

echo.
echo  Starte Microduck Companion...
"%~dp0.venv\Scripts\python.exe" -m microduck.app %*
exit /b %ERRORLEVEL%

:ensure_deps
set "VENV_DIR=%~1"
if not exist "%~dp0windows\requirements.txt" exit /b 0
if exist "%VENV_DIR%\.deps_installed" exit /b 0
echo.
echo  Installiere benoetigte Pakete aus windows\requirements.txt (einmalig, x64 + ARM64)...
echo  Installing required packages from windows\requirements.txt (one-time, x64 + ARM64)...
"%VENV_DIR%\Scripts\python.exe" -m pip install -r "%~dp0windows\requirements.txt"
if errorlevel 1 (
  echo  [INFO] Fallback: installiere Kernpakete (cryptography, paramiko, zeroconf, pillow)...
  "%VENV_DIR%\Scripts\python.exe" -m pip install cryptography paramiko zeroconf pillow
  if errorlevel 1 exit /b 1
)
echo installed>"%VENV_DIR%\.deps_installed"
exit /b 0
