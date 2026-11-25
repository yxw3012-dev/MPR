param([Parameter(Mandatory)][string]$BuildRunId)
$ErrorActionPreference = 'Stop'
if ($BuildRunId -cnotmatch '^[1-9][0-9]{0,19}$') { throw 'Supply the numeric Windows build run ID.' }
if (!$env:GH_TOKEN -or !$env:GITHUB_API_URL -or !$env:GITHUB_REPOSITORY -or !$env:GITHUB_SHA) {
    throw 'Actions provenance verification requires the workflow environment and read-only job token.'
}
$base = "$env:GITHUB_API_URL/repos/$env:GITHUB_REPOSITORY"
$headers = @{ Authorization = "Bearer $env:GH_TOKEN"; Accept = 'application/vnd.github+json' }
$run = Invoke-RestMethod -Uri "$base/actions/runs/$BuildRunId" -Headers $headers -TimeoutSec 30
if ($run.path -cne '.github/workflows/android-windows.yml' -or $run.conclusion -cne 'success' -or
    $run.event -cnotin @('push', 'workflow_dispatch') -or $run.head_branch -cne 'main' -or
    $run.head_sha -cne $env:GITHUB_SHA -or [string]$run.head_repository.id -cne $env:GITHUB_REPOSITORY_ID) {
    throw 'Choose a successful MPR Windows APK build for the exact main commit being deployed.'
}
$checks = Invoke-RestMethod -Uri "$base/actions/workflows/android-checks.yml/runs?branch=main&head_sha=$env:GITHUB_SHA&status=success&per_page=30" -Headers $headers -TimeoutSec 30
$passed = $checks.workflow_runs | Where-Object {
    $_.head_sha -ceq $env:GITHUB_SHA -and $_.head_branch -ceq 'main' -and
    $_.event -cin @('push', 'workflow_dispatch') -and $_.conclusion -ceq 'success'
}
if (!$passed) { throw 'The matching main commit has no successful hosted Android checks run yet.' }
"name=mpr-test-apk-$env:GITHUB_SHA-$($run.run_attempt)" | Add-Content -LiteralPath $env:GITHUB_OUTPUT
