@echo off
setlocal
cd /d "%~dp0"

rem Archive portable (runtime dans dotnet\) ou sortie publish autonome (Rrr.Companion.exe).
if exist "dotnet\dotnet.exe" (
  start "" "dotnet\dotnet.exe" "Rrr.Companion.dll"
) else (
  start "" "Rrr.Companion.exe"
)
endlocal
