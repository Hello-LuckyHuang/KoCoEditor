[CmdletBinding()]
param([string]$Jdk25 = $env:JAVA25_HOME)
$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$sourceApp = Join-Path $project 'desktopApp\build\compose\binaries\main\app\MyTextEditer\app'
$sourceConfig = Get-Content "$sourceApp\MyTextEditer.cfg" -Encoding UTF8
$main = ($sourceConfig | Where-Object { $_.StartsWith('app.mainclass=') }).Substring(14)
$classpath = $sourceConfig | Where-Object { $_.StartsWith('app.classpath=') } | ForEach-Object {
    $_.Substring(14).Replace('$APPDIR', $sourceApp)
}

if (!$Jdk25) {
    $candidates = @($env:JAVA_HOME) + @(Get-ChildItem "$HOME\.gradle\jdks" -Directory -Filter '*-25-*' -ErrorAction SilentlyContinue |
        Sort-Object @{Expression={ $_.Name -notlike 'eclipse_adoptium-*' }} | Select-Object -ExpandProperty FullName)
    $Jdk25 = $candidates | Where-Object {
        $_ -and (Test-Path "$_\bin\jpackage.exe") -and (Select-String -Quiet -Path "$_\release" -Pattern '^JAVA_VERSION="25[."]')
    } | Select-Object -First 1
}
if (!$Jdk25 -or !(Test-Path "$Jdk25\bin\jpackage.exe")) { throw 'Set JAVA25_HOME to a JDK 25 x64 installation.' }

$build = Join-Path $project 'desktopApp\build\windows'
$stage = Join-Path $build ([guid]::NewGuid().ToString('N'))
$inputDir = New-Item -ItemType Directory -Path "$stage\input" -Force
$runtime = "$stage\runtime"
$dest = "$stage\MyTextEditer"
$fat = "$inputDir\editor.jar"
Copy-Item "$sourceApp\skiko-windows-x64.dll*", "$sourceApp\icudtl.dat" -Destination $inputDir

# Keep classpath ordering and merge ServiceLoader files. A single jar reduces Windows file lookups.
Add-Type -AssemblyName System.IO.Compression.FileSystem
$seen=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
$services=@{}
$jar=[IO.Compression.ZipFile]::Open($fat,[IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($p in $classpath) {
        $source=[IO.Compression.ZipFile]::OpenRead($p)
        try {
            foreach ($entry in $source.Entries) {
                $key=$entry.FullName
                if ($key.EndsWith('/') -or $key -match '^META-INF/([^/]+\.(SF|RSA|DSA)|MANIFEST.MF|INDEX.LIST)$|(^|/)module-info.class$') {continue}
                if ($key.StartsWith("META-INF/services/")) {
                    $reader=[IO.StreamReader]::new($entry.Open())
                    try {$services[$key] += ($reader.ReadToEnd()+"`n")} finally {$reader.Dispose()}
                    continue
                }
                if (!$seen.Add($key)) {continue}
                $target=$jar.CreateEntry($key,[IO.Compression.CompressionLevel]::NoCompression).Open()
                $stream=$entry.Open()
                try { $stream.CopyTo($target) } finally { $stream.Dispose(); $target.Dispose() }
            }
        } finally {$source.Dispose()}
    }
    $services["META-INF/MANIFEST.MF"]="Manifest-Version: 1.0`r`nMulti-Release: true`r`n`r`n"
    foreach ($k in $services.Keys) {
        $writer=[IO.StreamWriter]::new($jar.CreateEntry($k).Open())
        try { $writer.Write($services[$k]) } finally {$writer.Dispose()}
    }
} finally { $jar.Dispose() }

$modules = 'java.desktop,java.logging,java.management,jdk.charsets,jdk.crypto.ec,jdk.unsupported,jdk.unsupported.desktop'
& "$Jdk25\bin\jlink.exe" --add-modules $modules --strip-debug --no-man-pages --no-header-files --output $runtime
if ($LASTEXITCODE) { throw 'jlink failed.' }

# Logical font mapping avoids a scan of every installed font when looking up Consolas.
if (Test-Path "$env:WINDIR\Fonts\consola.ttf") {
    $fontConfig = Get-Content "$runtime\lib\fontconfig.properties.src" -Raw -Encoding ASCII
    $fontConfig = $fontConfig.Replace('monospaced.plain.alphabetic=Courier New','monospaced.plain.alphabetic=Consolas')
    Set-Content "$runtime\lib\fontconfig.properties" -Value @($fontConfig, 'filename.Consolas=consola.ttf') -Encoding ASCII
}
& "$Jdk25\bin\jpackage.exe" --type app-image --runtime-image $runtime --input $inputDir --name MyTextEditer --main-jar editor.jar --main-class $main --dest $stage
if ($LASTEXITCODE) { throw 'jpackage failed.' }

$options = @($sourceConfig | Where-Object {
    $_.StartsWith('java-options=') -and $_ -notmatch 'java-options=-D(jpackage|compose.application.resources|skiko.library.path)'
} | ForEach-Object { $_.Substring(13) })
$options += @('--enable-native-access=ALL-UNNAMED', '-XX:-UsePerfData')
$config = "$dest\app\MyTextEditer.cfg"
foreach ($option in $options) { Add-Content $config "java-options=$option" -Encoding ASCII }
Add-Content $config 'java-options=-Dskiko.library.path=$APPDIR' -Encoding ASCII
Add-Content $config 'java-options=-XX:AOTCache=$APPDIR\editor.aot' -Encoding ASCII

# AOT is built once, using generated input only. No process is kept after this build.
$sample = "$stage\sample.log"
[IO.File]::WriteAllText($sample, ("2026-12-15 12:00 INFO  MyTextEditer build sample " + [char]0x4e2d + [char]0x6587 + [Environment]::NewLine) * 4096)
$archive = "$dest\app\editor.aot"
$old = @($env:MTE_BENCH_START,$env:MTE_BENCH_RESULT,$env:MTE_BENCH_EXIT)
try {
    $env:MTE_BENCH_RESULT = "$stage\training.csv"
    $env:MTE_BENCH_EXIT = '1'
    $env:MTE_BENCH_START = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    # JDK 25 can generate mismatched adapter stubs across launches. Keep the class cache only for those entries.
    & "$dest\runtime\bin\java.exe" @options "-Dskiko.library.path=$dest\app" -XX:+UnlockDiagnosticVMOptions -XX:-AOTAdapterCaching "-XX:AOTCacheOutput=$archive" -cp "$dest\app\editor.jar" $main $sample
    if ($LASTEXITCODE -or !(Test-Path $archive) -or !(Test-Path $env:MTE_BENCH_RESULT)) { throw 'AOT cache creation failed.' }
} finally {
    $env:MTE_BENCH_START,$env:MTE_BENCH_RESULT,$env:MTE_BENCH_EXIT = $old
}
Set-Content "$build\current.txt" -Value $dest -Encoding UTF8
Write-Output $dest
