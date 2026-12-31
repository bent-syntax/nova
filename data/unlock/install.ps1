<# Installs the sign-in add-on for "hey Nova, ontgrendel". Start it with install.cmd; uninstall.cmd removes everything.
   Asks for the Windows password (not the PIN), checks it, and stores it as a private LSA secret: readable by administrators and Windows only.
   Keeps the PIN and the password on the sign-in screen as they are. -Test: tries the storage with a made-up value and installs nothing. #>
param([switch]$Remove, [switch]$Test)
$ErrorActionPreference = 'Stop'
$id = '{5B8C0C3E-6E0B-4E0D-9B57-3C1E5A7D42F1}'; $dir = "$env:ProgramFiles\NovaUnlock"; $set = 'HKLM:\SOFTWARE\NovaUnlock'
$cls = "HKLM:\SOFTWARE\Classes\CLSID\$id"; $prov = "HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Authentication\Credential Providers\$id"
$me = [Security.Principal.WindowsIdentity]::GetCurrent()
if (-not (New-Object Security.Principal.WindowsPrincipal $me).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw 'Start install.cmd or uninstall.cmd instead.' }
if (-not [Environment]::Is64BitProcess) { throw 'This is a 32-bit PowerShell. Start it from the normal Explorer.' }
Add-Type -TypeDefinition @'
using System; using System.Runtime.InteropServices;
public static class Lsa {
    [StructLayout(LayoutKind.Sequential)] struct Str { public ushort Length, Max; public IntPtr Buffer; }
    [StructLayout(LayoutKind.Sequential)] struct Attr { public int Length; public IntPtr Root, Name; public uint Flags; public IntPtr Sd, Qos; }
    [DllImport("advapi32")] static extern uint LsaOpenPolicy(IntPtr system, ref Attr a, uint access, out IntPtr h);
    [DllImport("advapi32")] static extern uint LsaStorePrivateData(IntPtr h, ref Str key, IntPtr data);
    [DllImport("advapi32")] static extern uint LsaRetrievePrivateData(IntPtr h, ref Str key, out IntPtr data);
    [DllImport("advapi32")] static extern uint LsaFreeMemory(IntPtr p);
    [DllImport("advapi32")] static extern uint LsaClose(IntPtr h);
    [DllImport("advapi32")] static extern int LsaNtStatusToWinError(uint s);
    [DllImport("advapi32", CharSet = CharSet.Unicode, SetLastError = true)] static extern bool LogonUserW(string user, string domain, IntPtr password, int type, int provider, out IntPtr token);
    [DllImport("kernel32")] static extern bool CloseHandle(IntPtr h);
    static IntPtr Open(uint access) { Attr a = new Attr(); IntPtr h; Check(LsaOpenPolicy(IntPtr.Zero, ref a, access, out h)); return h; }
    static void Check(uint s) { if (s != 0) throw new System.ComponentModel.Win32Exception(LsaNtStatusToWinError(s)); }
    static Str Make(IntPtr text, int chars) { Str s = new Str(); s.Buffer = text; s.Length = (ushort)(chars * 2); s.Max = (ushort)(chars * 2 + 2); return s; }
    public static void Store(string key, IntPtr text, int chars) {   // text zero = delete
        IntPtr k = Marshal.StringToHGlobalUni(key), h = Open(0x20), d = IntPtr.Zero; Str n = Make(k, key.Length);
        try {
            if (text != IntPtr.Zero) { d = Marshal.AllocHGlobal(Marshal.SizeOf(typeof(Str))); Marshal.StructureToPtr(Make(text, chars), d, false); }
            uint s = LsaStorePrivateData(h, ref n, d); if (text != IntPtr.Zero || s != 0xC0000034) Check(s);   // 0xC0000034: there was nothing to delete
        } finally { LsaClose(h); Marshal.FreeHGlobal(k); if (d != IntPtr.Zero) Marshal.FreeHGlobal(d); }
    }
    public static int Length(string key) {   // -1 = nothing stored
        IntPtr k = Marshal.StringToHGlobalUni(key), h = Open(4), p; Str n = Make(k, key.Length);
        try { uint s = LsaRetrievePrivateData(h, ref n, out p); if (s == 0xC0000034) return -1; Check(s); int l = ((Str)Marshal.PtrToStructure(p, typeof(Str))).Length / 2; LsaFreeMemory(p); return l; }
        finally { LsaClose(h); Marshal.FreeHGlobal(k); }
    }
    public static int TryLogon(string user, string domain, IntPtr password) {   // 0 = right
        IntPtr t; if (LogonUserW(user, domain, password, 2, 0, out t)) { CloseHandle(t); return 0; } return Marshal.GetLastWin32Error();
    }
}
'@
function Remove-All {
    foreach ($k in $prov, $cls, $set) { if (Test-Path -LiteralPath $k) { Remove-Item -LiteralPath $k -Recurse -Force } }
    [Lsa]::Store('L$NovaUnlock', [IntPtr]::Zero, 0)
    try { foreach ($f in "$dir\NovaUnlock.dll", $dir) { if (Test-Path $f) { Remove-Item $f -Force } } }
    catch { Write-Host "The file in $dir is still in use. Windows no longer loads it; delete it after a restart." }
}
if ($Test) {
    $p = [Runtime.InteropServices.Marshal]::StringToHGlobalUni('made-up')
    [Lsa]::Store('L$NovaUnlockTest', $p, 7); if ([Lsa]::Length('L$NovaUnlockTest') -ne 7) { throw 'store' }
    [Lsa]::Store('L$NovaUnlockTest', [IntPtr]::Zero, 0); if ([Lsa]::Length('L$NovaUnlockTest') -ne -1) { throw 'delete' }
    [Lsa]::Store('L$NovaUnlockTest', [IntPtr]::Zero, 0)
    if ([Lsa]::TryLogon('nova-test-no-such-user', '.', $p) -ne 1326) { throw 'logon' }
    'install test ok'; exit
}
if ($Remove) { Remove-All; 'Removed: the add-on, its settings and the stored password. Your PIN and password work as before.'; exit }

if ($me.Owner.Value -ne 'S-1-5-32-544') { throw 'Double-click install.cmd in the normal Explorer: started like this, programs without administrator rights could change the installed file.' }
$dll = "$PSScriptRoot\out\NovaUnlock.dll"; if (-not (Test-Path $dll)) { throw 'Run build.cmd first.' }
$domain, $user = $me.Name -split '\\', 2
"Account: $user"; 'Type your Windows PASSWORD (not the PIN). It stays on this laptop.'
$s = Read-Host 'Password' -AsSecureString
if (-not $s.Length) { throw 'No password given. An account without a password cannot be used for this.' }
$p = [Runtime.InteropServices.Marshal]::SecureStringToGlobalAllocUnicode($s)
try {
    $e = [Lsa]::TryLogon($user, $domain, $p)
    if ($e) { throw "Windows refuses this password (error $e). Nothing was changed." }
    New-Item -ItemType Directory -Force $dir | Out-Null; Copy-Item $dll "$dir\NovaUnlock.dll" -Force   # first: when the file is in use, nothing else was changed
    try {
        foreach ($k in $prov, $cls, $set) { if (Test-Path -LiteralPath $k) { Remove-Item -LiteralPath $k -Recurse -Force } }
        [Lsa]::Store('L$NovaUnlock', $p, $s.Length)
        New-Item $set -Force | Out-Null; Set-ItemProperty $set Owner $me.User.Value
        New-Item "$cls\InprocServer32" -Force | Out-Null; Set-ItemProperty -LiteralPath $cls '(default)' 'NovaUnlock'
        Set-ItemProperty -LiteralPath "$cls\InprocServer32" '(default)' "$dir\NovaUnlock.dll"; Set-ItemProperty -LiteralPath "$cls\InprocServer32" ThreadingModel Apartment
        & "$PSScriptRoot\out\test.exe" "$dir\NovaUnlock.dll" real | Tee-Object -Variable out; if ($LASTEXITCODE -or $out -match 'no pipe') { throw 'The installed file fails its test.' }
        New-Item $prov -Force | Out-Null; Set-ItemProperty -LiteralPath $prov '(default)' 'NovaUnlock'   # last: from here on Windows loads it
    } catch { Remove-All; throw "$_ Everything was removed again." }
} finally { [Runtime.InteropServices.Marshal]::ZeroFreeGlobalAllocUnicode($p) }
'Installed. Lock with Windows+L and say: hey Nova, ontgrendel.'
