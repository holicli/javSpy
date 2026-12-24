@echo off
where pythonw.exe >nul 2>nul
if errorlevel 1 (
    echo Python 3 with Tkinter is required.
    pause
    exit /b 1
)
start "" pythonw.exe "%~dp0sanguo-save-editor.pyw"
