$ErrorActionPreference = 'Stop'
$hkcu = [Microsoft.Win32.Registry]::CurrentUser
$hkcu.DeleteSubKeyTree('Software\Classes\*\shell\MyTextEditer', $false)
$run = $hkcu.OpenSubKey('Software\Microsoft\Windows\CurrentVersion\Run', $true)
if ($run) {
    try { $run.DeleteValue('MyTextEditer', $false) } finally { $run.Dispose() }
}
Write-Output 'Context menu removed. Close all editor windows before deleting installed app-* directories in %LOCALAPPDATA%\MyTextEditer.'
