# Run against the local VXII stack. Restart only Resources during the 120 second pause.
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $RuntimeClasspath,
    [Parameter(Mandatory)] [string] $OutputDirectory,
    [string] $DataDir = "$HOME/.klab",
    [string] $Java = "java"
)
$ErrorActionPreference = 'Stop'
function Get-ValueTestState {
    $status = Invoke-RestMethod -Uri 'http://127.0.0.1:8091/reasoner/public/status' -NoProxy -TimeoutSec 10
    $candidate = $status.metadata.delegate.'semantic.candidate'
    if (!$status.operational -or $candidate.logicalStatus -ne 'VALID' -or $candidate.acceptedGeneration -le 0) {
        throw 'A settled local Reasoner is required'
    }
    return @{
        revision = $candidate.acceptedGeneration
        runtime = (Get-Content -Raw -LiteralPath "$DataDir/run/runtime.pid").Trim()
        resources = (Get-Content -Raw -LiteralPath "$DataDir/run/resources.pid").Trim()
        reasoner = (Get-Content -Raw -LiteralPath "$DataDir/run/reasoner.pid").Trim()
    }
}
$report = (New-Item -ItemType Directory -Path $OutputDirectory).FullName
$profiler = (Resolve-Path -LiteralPath "$PSScriptRoot/../VxiiSuiteProfile.java").Path
$before = Get-ValueTestState
Write-Output 'Restart only Resources when Runtime prints VXII_VALUE_RESTART_RESOURCES'
& $Java -Xmx768m -XX:ActiveProcessorCount=4 -XX:TieredStopAtLevel=1 '-Dfile.encoding=UTF-8' '-Dklab.services.localOnly=true' -cp $RuntimeClasspath $profiler $report building_restart 1 "$PSScriptRoot/restart.kactors" *> "$report/client.log"
if ($LASTEXITCODE -ne 0) { throw "Restart fixture failed. See $report" }
$after = Get-ValueTestState
if ($before.resources -eq $after.resources -or $before.runtime -ne $after.runtime -or $before.reasoner -ne $after.reasoner) {
    throw 'The exercise requires a Resources restart with the same Runtime and Reasoner processes'
}
$run = Get-Content -Raw -LiteralPath "$report/run-1.json" | ConvertFrom-Json
$signals = @($run.children[0].children | ForEach-Object { $_.delegate.text } |
    Where-Object { $_ -match '^VXII_VALUE_(REUSED|RECOMPUTED)\s*$' } | ForEach-Object { $_.Trim() })
$expected = if ($before.revision -eq $after.revision) { 'VXII_VALUE_REUSED' } else { 'VXII_VALUE_RECOMPUTED' }
if ($signals.Count -ne 1 -or $signals[0] -ne $expected) {
    throw "Expected $expected for knowledge revision $($before.revision) -> $($after.revision). See $report"
}
"Verified $expected for knowledge revision $($before.revision) -> $($after.revision)"
