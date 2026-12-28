# Restart Resources separately when the marker appears on Runtime standard output.
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $RuntimeClasspath,
    [Parameter(Mandatory)] [string] $OutputDirectory,
    [string] $DataDir = "$HOME/.klab",
    [string] $Java = "java"
)
$ErrorActionPreference = 'Stop'

function Get-DistributedTestState {
    $snapshot = [ordered]@{}
    foreach ($name in 'resources', 'reasoner', 'resolver', 'runtime') {
        $snapshot[$name] = (Get-Content -Raw -LiteralPath "$DataDir/run/$name.pid").Trim()
        $port = @{ resources=8092; reasoner=8091; resolver=8093; runtime=8094 }[$name]
        $status = Invoke-RestMethod -Uri "http://127.0.0.1:$port/$name/public/status" -NoProxy -TimeoutSec 10
        if (!$status.operational -or !$status.available) { throw "$name is unavailable" }
        if ($name -eq 'reasoner') {
            $candidate = $status.metadata.delegate.'semantic.candidate'
            if ($candidate.logicalStatus -ne 'VALID' -or $candidate.acceptedGeneration -le 0) {
                throw 'Expected an accepted semantic generation'
            }
            $snapshot.revision = $candidate.acceptedGeneration
        }
    }
    return $snapshot
}

$report = (New-Item -ItemType Directory -Path $OutputDirectory).FullName
$profiler = (Resolve-Path -LiteralPath "$PSScriptRoot/../VxiiSuiteProfile.java").Path
$before = Get-DistributedTestState
$before | ConvertTo-Json | Set-Content "$report/before.json"
Write-Output 'Restart only Resources once Runtime prints VXII_DISTRIBUTED_RESTART_RESOURCES'
& $Java -Xmx900m -XX:ActiveProcessorCount=3 '-Dfile.encoding=UTF-8' '-Dklab.services.localOnly=true' `
    -cp $RuntimeClasspath $profiler $report full 1 "$PSScriptRoot/restart.kactors" *> "$report/client.log"
$code = $LASTEXITCODE
$after = Get-DistributedTestState
$after | ConvertTo-Json | Set-Content "$report/after.json"
if ($code -ne 0) { throw "Restart fixture failed. See $report" }
if ($before.resources -eq $after.resources) { throw 'Resources did not restart' }
if ($before.revision -eq $after.revision) { throw 'No new semantic generation was accepted' }
foreach ($name in 'reasoner', 'resolver', 'runtime') {
    if ($before[$name] -ne $after[$name]) { throw "$name also restarted" }
}
$run = Get-Content -Raw -LiteralPath "$report/run-1.json" | ConvertFrom-Json
$signals = @($run.children[0].children | ForEach-Object { $_.delegate.text } |
    Where-Object { $_ -match '^VXII_DISTRIBUTED_(REUSED|RECOMPUTED)\s*$' } | ForEach-Object { $_.Trim() })
if ($signals.Count -ne 1) { throw "Missing or ambiguous replay outcome. See $report" }
if ($signals[0] -eq 'VXII_DISTRIBUTED_REUSED') {
    throw 'Projection reused after the accepted generation changed'
}
Write-Output "$($signals[0]) on generation $($before.revision) -> $($after.revision)"
