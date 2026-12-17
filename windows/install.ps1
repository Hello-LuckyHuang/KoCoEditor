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
if (!(Test-Path "$dist\KoCoEditor.exe") -or !(Test-Path "$dist\app\editor.aot")) {
    throw 'Build the Windows package first.'
}
$homeDir = Join-Path $env:LOCALAPPDATA 'KoCoEditor'
$legacyDir = Join-Path $env:LOCALAPPDATA 'MyTextEditer'
[IO.Directory]::CreateDirectory($homeDir) | Out-Null
# Import user data once. Never bring over old binaries, lock files or temporary files.
$marker = Join-Path $homeDir '.profile-initialized'
if (!(Test-Path -LiteralPath $marker)) {
    foreach ($name in 'settings.properties','settings.backup.properties','bounds.txt','workspace.properties','recent-files.txt','recent-projects.txt','lsp.json') {
        $source = Join-Path $legacyDir $name
        $target = Join-Path $homeDir $name
        if ((Test-Path -LiteralPath $source -PathType Leaf) -and !(Test-Path -LiteralPath $target)) {
            [IO.File]::Copy($source, $target, $false)
        }
    }
    foreach ($folder in 'drafts','terminals') {
        $source = Join-Path $legacyDir $folder
        if (!(Test-Path -LiteralPath $source -PathType Container)) { continue }
        $filter = if ($folder -eq 'drafts') { '*.draft' } else { '*.properties' }
        $dest = Join-Path $homeDir $folder
        [IO.Directory]::CreateDirectory($dest) | Out-Null
        foreach ($file in (Get-ChildItem -LiteralPath $source -File -Filter $filter)) {
            $target = Join-Path $dest $file.Name
            if (!(Test-Path -LiteralPath $target)) { [IO.File]::Copy($file.FullName, $target, $false) }
        }
    }
    [IO.File]::WriteAllText($marker, '1')
}
$app = Join-Path $homeDir ('app-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
Copy-Item -LiteralPath $dist -Destination $app -Recurse
$exe = Join-Path $app 'KoCoEditor.exe'
$hkcu = [Microsoft.Win32.Registry]::CurrentUser
$verb = $hkcu.CreateSubKey('Software\Classes\*\shell\KoCoEditor')
try {
    $verb.SetValue('', ("{0} KoCoEditor {1}{2}" -f [char]0x7528,[char]0x6253,[char]0x5f00))
    $verb.SetValue('Icon', ('"{0}",0' -f $exe))
    $verb.SetValue('MultiSelectModel','Single')
    $command = $verb.CreateSubKey('command')
    try { $command.SetValue('', ('"{0}" "%1"' -f $exe)) } finally { $command.Dispose() }
} finally { $verb.Dispose() }

$oldVerb = 'Software\Classes\*\shell\MyTextEditer'
$oldCommand = $hkcu.OpenSubKey("$oldVerb\command")
if ($oldCommand) {
    try { $previous = $oldCommand.GetValue('') } finally { $oldCommand.Dispose() }
    if ($previous -like ('"{0}\app-*\MyTextEditer.exe" "%1"' -f $legacyDir)) {
        $hkcu.DeleteSubKeyTree($oldVerb, $false)
    }
}

# Clean up only the previous installer's optional login entry.
$run = $hkcu.OpenSubKey('Software\Microsoft\Windows\CurrentVersion\Run', $true)
if ($run) {
    try {
        if ($run.GetValue('MyTextEditer') -like ('"{0}\app-*\OpenText.exe" *' -f $legacyDir)) {
            $run.DeleteValue('MyTextEditer', $false)
        }
    } finally { $run.Dispose() }
}
Write-Output $exe
