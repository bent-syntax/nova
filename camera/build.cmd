@echo off
rem Builds NovaCamera.dll (for Windows' camera service) and novacam.exe (the helper). Afterwards install.ps1 once as administrator, when the dll changed.
cd /d "%~dp0"
call "C:\Program Files (x86)\Microsoft Visual Studio\18\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul || exit /b 1
if not exist build mkdir build
set F=/nologo /std:c++17 /EHsc /O2 /MT /W3 /DUNICODE /D_UNICODE /Fobuild\
cl %F% /LD source.cpp /Fe:build\NovaCamera.dll /link /DEF:source.def mfplat.lib mf.lib mfuuid.lib mfsensorgroup.lib ole32.lib advapi32.lib user32.lib || exit /b 1
cl %F% helper.cpp /Fe:novacam.exe /link mfplat.lib mf.lib mfuuid.lib mfreadwrite.lib mfsensorgroup.lib ole32.lib user32.lib || exit /b 1
