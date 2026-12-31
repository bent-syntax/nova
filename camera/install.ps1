# Puts NovaCamera.dll where Windows' camera service may load it, and tells Windows about it. Needs administrator rights. With -Remove it is taken away again.
param([switch]$Remove)
$ErrorActionPreference = 'Stop'
$id = '{7C1B6D3E-52A4-4F0E-9B61-3D2A8E50C7F4}'; $key = "HKLM:\SOFTWARE\Classes\CLSID\$id"; $to = "$env:ProgramFiles\NovaCamera"
try {
    Stop-Process -Name novacam -Force -ErrorAction SilentlyContinue
    foreach ($s in 'FrameServerMonitor', 'FrameServer') { Stop-Service $s -Force -ErrorAction SilentlyContinue }
    if ($Remove) { Remove-Item $key, $to -Recurse -Force -ErrorAction SilentlyContinue; 'removed' | Set-Content "$PSScriptRoot\install.log"; return }
    New-Item -ItemType Directory -Force $to | Out-Null
    Copy-Item "$PSScriptRoot\build\NovaCamera.dll" $to -Force
    New-Item "$key\InprocServer32" -Force | Out-Null
    Set-ItemProperty $key '(default)' 'Nova Camera'
    Set-ItemProperty "$key\InprocServer32" '(default)' "$to\NovaCamera.dll"
    Set-ItemProperty "$key\InprocServer32" 'ThreadingModel' 'Both'
    'installed' | Set-Content "$PSScriptRoot\install.log"
} catch { "$_" | Set-Content "$PSScriptRoot\install.log"; exit 1 }
