# Starts Nova hidden, unless she already runs. Called at login by the "Nova" shortcut in the Startup folder (Win+R, shell:startup).
# -Restart stops her first. -Stop only stops her: the webcam and the icon next to the clock stay. -Quit stops everything, to put a new nova.exe in place.
# The menu of the icon (tray.ratel) uses this script. Exit code 2: she sleeps, nothing was done.
param([switch]$Restart, [switch]$Stop, [switch]$Quit)
$here = $PSScriptRoot; $exe = "$here\nova.exe"
if (-not (Test-Path $exe)) { throw "$exe is not there. Build it: ..\ratel\ratel.exe build nova.ratel -o nova.exe" }
$lock = New-Object Threading.Mutex($false, 'NovaStart')   # two starts at the same moment must not give two Novas
try { [void]$lock.WaitOne() } catch [Threading.AbandonedMutexException] { }   # the other one ended without releasing: the lock is ours
$all = { Get-CimInstance Win32_Process -Filter "Name='nova.exe'" | Where-Object { $_.ExecutablePath -eq $exe } }
$main = { & $all | Where-Object { $_.CommandLine -match 'nova\.exe"?\s*$' } }      # the parts (overlay, hands) end with it
if ($Restart -or $Stop -or $Quit) {
    if (& $all | Where-Object { $_.CommandLine -match 'nova\.exe"? cover' }) { 'Nova sleeps now. Wake her first ("hey nova, wakker worden").'; exit 2 }
    $which = if ($Stop) { '' } elseif ($Restart) { '(webcam)?' } else { '(webcam|tray|chat)?' }
    & $all | Where-Object { $_.CommandLine -match "nova\.exe`"?\s*$which\s*`$" } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
    Start-Sleep 2
    if (& $main) { throw 'Nova does not stop. Nothing was started.' }
    if ($Stop -or $Quit) { 'stopped'; exit }
}
Start-Process $exe -ArgumentList 'webcam' -WorkingDirectory $here -WindowStyle Hidden   # the face phone as webcam; a second one ends by itself
Start-Process $exe -ArgumentList 'tray' -WorkingDirectory $here -WindowStyle Hidden     # the icon next to the clock; the same
if (& $main) { 'already runs'; exit }
if (Test-Path "$here\nova.log") { Copy-Item "$here\nova.log" "$here\nova.previous.log" -Force }   # what happened before a crash or restart
Start-Process $exe -WorkingDirectory $here -WindowStyle Hidden -RedirectStandardOutput "$here\nova.log" -RedirectStandardError "$here\nova.err"
'started'
