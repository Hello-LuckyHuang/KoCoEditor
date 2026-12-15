[CmdletBinding()]
param([switch]$NoBuild, [string]$Jdk25 = $env:JAVA25_HOME)
$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
if (!$NoBuild) {
    Push-Location $project
    try {
        & .\gradlew.bat --no-configuration-cache :desktopApp:createDistributable
        if ($LASTEXITCODE) { throw 'Gradle packaging failed.' }
        & "$PSScriptRoot\package.ps1" -Jdk25 $Jdk25
    } finally { Pop-Location }
}
$dist = Get-Content "$project\desktopApp\build\windows\current.txt" -Encoding UTF8 -First 1
if (!(Test-Path "$dist\MyTextEditer.exe") -or !(Test-Path "$dist\app\editor.aot")) {
    throw 'Build the Windows package first.'
}
$homeDir = Join-Path $env:LOCALAPPDATA 'MyTextEditer'
$app = Join-Path $homeDir ('app-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
Copy-Item -LiteralPath $dist -Destination $app -Recurse
$exe = Join-Path $app 'MyTextEditer.exe'
$hkcu = [Microsoft.Win32.Registry]::CurrentUser
$verb = $hkcu.CreateSubKey('Software\Classes\*\shell\MyTextEditer')
try {
    $verb.SetValue('', ("{0} MyTextEditer {1}{2}" -f [char]0x7528,[char]0x6253,[char]0x5f00))
    $verb.SetValue('Icon', ('"{0}",0' -f $exe))
    $verb.SetValue('MultiSelectModel','Single')
    $command = $verb.CreateSubKey('command')
    try { $command.SetValue('', ('"{0}" "%1"' -f $exe)) } finally { $command.Dispose() }
} finally { $verb.Dispose() }

# Clean up only the previous installer's optional login entry.
$run = $hkcu.OpenSubKey('Software\Microsoft\Windows\CurrentVersion\Run', $true)
if ($run) {
    try {
        if ($run.GetValue('MyTextEditer') -like ('"{0}\app-*\OpenText.exe" *' -f $homeDir)) {
            $run.DeleteValue('MyTextEditer', $false)
        }
    } finally { $run.Dispose() }
}
Write-Output $exe
