# Run against the local authenticated VXII stack with Runtime stdout redirected to a file.
# The same context remains open across all three published edits.
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $RuntimeClasspath,
    [Parameter(Mandatory)] [string] $RuntimeOutput,
    [Parameter(Mandatory)] [string] $OutputDirectory,
    [string] $DataDir = "$HOME/.klab",
    [string] $Java = "java"
)
$ErrorActionPreference = 'Stop'
$folder = (Resolve-Path -LiteralPath "$DataDir/services/resources/workspaces/klab.staging.vxii/src/staging/vxii/test").Path
$target = Join-Path $folder 'building_revision.kim'
$fixture = Join-Path $PSScriptRoot 'building_revision.kim'
$original = [IO.File]::ReadAllText($fixture)
$expected = $original
$low = $original.Replace('model 2000001 as', 'model 2000000 as')
$masked = $low.Replace('model 0.71 as', 'model 0.70 as')
if ($original -eq $low -or $low -eq $masked) { throw 'Unexpected source fixture' }
$report = (New-Item -ItemType Directory -Path $OutputDirectory).FullName
$profiler = (Resolve-Path -LiteralPath "$PSScriptRoot/../VxiiSuiteProfile.java").Path
$log = (Get-Item -LiteralPath $RuntimeOutput).FullName

function Assert-OwnedFixture {
    $file = Get-Item -LiteralPath $target
    if ($file.CreationTimeUtc -ne $created -or
        ($file.Attributes -band [IO.FileAttributes]::ReparsePoint) -or
        [IO.File]::ReadAllText($target) -cne $expected) {
        throw "Fixture was changed elsewhere. Leaving $target untouched"
    }
}

# Exclusive creation prevents overwriting an existing model.
[IO.File]::Copy($fixture, $target, $false)
$created = (Get-Item -LiteralPath $target).CreationTimeUtc
try {
    Start-Sleep -Seconds 8
    $offset = (Get-Item -LiteralPath $log).Length
    $arguments = @('-Xmx768m', '-XX:ActiveProcessorCount=4', '-XX:TieredStopAtLevel=1',
        '-Dklab.services.localOnly=true', '-Dfile.encoding=UTF-8', '-cp', ('"{0}"' -f $RuntimeClasspath), ('"{0}"' -f $profiler),
        ('"{0}"' -f $report), 'full', '1', ('"{0}/edits.kactors"' -f $PSScriptRoot))
    $run = Start-Process -FilePath $Java -ArgumentList $arguments -WindowStyle Hidden -PassThru -RedirectStandardOutput "$report/out.log" -RedirectStandardError "$report/err.log"
    $deadline = (Get-Date).AddMinutes(5)
    $step = 0
    $markers = @('PRICE', 'FLOOD', 'RESTORE')
    $sources = @($low, $masked, $original)
    while (!$run.HasExited -and (Get-Date) -lt $deadline) {
        Start-Sleep -Milliseconds 500
        if ($step -eq $markers.Count) { continue }
        $stream = [IO.File]::Open($log, 'Open', 'Read', 'ReadWrite')
        try {
            $stream.Position = $offset
            $reader = [IO.StreamReader]::new($stream)
            $text = $reader.ReadToEnd()
            if (!$text.Contains("VXII_VALUE_EDIT_$($markers[$step])")) { continue }
            $offset = $stream.Position
        } finally { $stream.Dispose() }
        Assert-OwnedFixture
        [IO.File]::WriteAllText($target, $sources[$step], [Text.UTF8Encoding]::new($false))
        $expected = $sources[$step]
        Write-Output "Published edit $($markers[$step]) at $(Get-Date -Format 'HH:mm:ss')"
        $step++
    }
    if (!$run.HasExited) { throw 'Test timed out' }
    $run.WaitForExit()
    if ($run.ExitCode -ne 0 -or $step -ne $markers.Count) { throw "Edit test failed. See $report" }
    Write-Output "All three edits verified in $report/run-1.json"
} finally {
    Assert-OwnedFixture
    Remove-Item -LiteralPath $target
}
