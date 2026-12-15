[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$File,
    [ValidateRange(1,100)][int]$Count = 5
)
$ErrorActionPreference = 'Stop'
$sample = Get-Item -LiteralPath $File
if ($sample.PSIsContainer) { throw 'Select a regular text file.' }
$verb = [Microsoft.Win32.Registry]::ClassesRoot.OpenSubKey('*\shell\MyTextEditer\command')
if (!$verb -or $verb.GetValue('') -notlike '*\MyTextEditer.exe" "%1"') { throw 'Run windows\install.ps1 first.' }
$start = [Diagnostics.ProcessStartInfo]::new($sample.FullName)
$start.UseShellExecute = $true
$start.Verb = 'MyTextEditer'
$old = @($env:MTE_BENCH_START,$env:MTE_BENCH_RESULT,$env:MTE_BENCH_EXIT)
try {
    $env:MTE_BENCH_EXIT = '1'
    for ($iteration = 1; $iteration -le $Count; $iteration++) {
        if (Get-Process -Name MyTextEditer,OpenText -ErrorAction SilentlyContinue) {
            throw 'Close the existing editor windows before measuring a cold launch.'
        }
        $result = Join-Path ([IO.Path]::GetTempPath()) ('mte-' + [guid]::NewGuid().ToString('N') + '.csv')
        $env:MTE_BENCH_RESULT = $result
        $env:MTE_BENCH_START = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
        $proc = [Diagnostics.Process]::Start($start)
        if (!$proc -or !$proc.WaitForExit(60000)) { throw 'Editor did not exit within 60 seconds.' }
        if ($proc.ExitCode -ne 0 -or !(Test-Path -LiteralPath $result)) { throw 'No measurement from the editor.' }
        $values = (Get-Content -LiteralPath $result -First 1).Split(',')
        Remove-Item -LiteralPath $result
        [pscustomobject]@{
            Run = $iteration
            EditorPID = [int]$values[0]
            Bytes = $sample.Length
            MainMs = [int]$values[1]
            DocumentMs = [int]$values[2]
            ToolbarMs = [int]$values[3]
            ReadyMs = [int]$values[4]
        }
        $proc.Dispose()
    }
} finally {
    $env:MTE_BENCH_START,$env:MTE_BENCH_RESULT,$env:MTE_BENCH_EXIT = $old
}
