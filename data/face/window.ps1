# The face of the desk phone in a window on this PC. Click = tap, hold = menu. Comes back by itself after a loose cable; closing the window ends it.
# Needs: winget install Genymobile.scrcpy
$adb = (Get-Command adb).Source; $env:ADB = $adb   # one adb for everything: another version would stop the running one
$scrcpy = (Get-Command scrcpy).Source
if (Get-Process scrcpy -ErrorAction SilentlyContinue | Where-Object MainWindowTitle -eq 'Nova gezicht') { exit }
while ($true) {
    $phone = & $adb devices -l | Where-Object { $_ -match '^(\S+)\s+device .*model:23053RN02Y\b' } | ForEach-Object { $Matches[1] } | Select-Object -First 1
    if (-not $phone) { Start-Sleep 2; continue }
    & $scrcpy -s $phone --no-audio --no-clipboard-autosync --max-fps=60 --window-width=1100 "--window-title=Nova gezicht" *> $null
    if ($LASTEXITCODE -eq 0) { exit }   # closed by the user; 2 = the phone went away, 1 = it could not start
    Start-Sleep 2
}
