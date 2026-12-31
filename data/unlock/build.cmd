@echo off
rem Builds NovaUnlock.dll and tests it outside the sign-in screen. Needs the Visual Studio C++ build tools. Changes nothing in Windows.
setlocal & cd /d "%~dp0" & if not exist out mkdir out
for /f "usebackq delims=" %%i in (`"%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath`) do call "%%i\VC\Auxiliary\Build\vcvars64.bat" >nul
set F=/nologo /std:c++17 /EHsc /W4 /WX /O2 /MT /GS /guard:cf /DUNICODE /D_UNICODE /DWIN32_LEAN_AND_MEAN /Foout\
set L=advapi32.lib ole32.lib secur32.lib wtsapi32.lib credui.lib user32.lib gdi32.lib
cl %F% /LD NovaUnlock.cpp /Fe:out\NovaUnlock.dll /link /DEF:NovaUnlock.def /guard:cf %L% || exit /b 1
cl %F% /DNOVA_TEST /LD NovaUnlock.cpp /Fe:out\test.dll /link /DEF:NovaUnlock.def %L% || exit /b 1
cl %F% test.cpp /Fe:out\test.exe /link %L% || exit /b 1
