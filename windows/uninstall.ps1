$ErrorActionPreference = 'Stop'
$hkcu = [Microsoft.Win32.Registry]::CurrentUser
$hkcu.DeleteSubKeyTree('Software\Classes\*\shell\KoCoEditor', $false)
$run = $hkcu.OpenSubKey('Software\Microsoft\Windows\CurrentVersion\Run', $true)
if ($run) {
    try { $run.DeleteValue('KoCoEditor', $false) } finally { $run.Dispose() }
}
Write-Output 'Context menu removed. Close all editor windows before deleting installed app-* directories in %LOCALAPPDATA%\KoCoEditor.'
