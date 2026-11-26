param(
    [ValidateSet('Preflight', 'Install')][string]$Mode = 'Preflight',
    [string]$ArtifactDirectory,
    [string]$ExpectedCommit,
    [Parameter(Mandatory)][string]$ReportDirectory,
    [ValidateRange(0, 180)][int]$WaitSeconds = 35,
    [switch]$AllowUsb,
    [string]$Endpoint = $env:MPR_ADB_ENDPOINT,
    [switch]$CaptureScreenshot
)
. (Join-Path $PSScriptRoot 'MprAndroid.ps1')
. (Join-Path $PSScriptRoot 'MprAdb.ps1')

function Get-InstalledVersion {
    $result = Invoke-MprAdb $tools.Adb @('-s', $device.Id, 'shell', 'dumpsys', 'package', $MprPackage)
    if ($result.ExitCode -ne 0 -or $result.Output -notmatch '(?m)^\s*versionCode=(\d+)\b') {
        throw 'The installed MPR version could not be verified on PKT110. Check that the existing authorized MPR package and Android user are available.'
    }
    [long]$Matches[1]
}

function Get-MprStartupEvents {
    param([string]$StartTime)
    $crashes = Invoke-MprAdb $tools.Adb @('-s', $device.Id, 'logcat', '-b', 'crash', '-d', '-v', 'threadtime', '-T', $StartTime)
    $anrs = Invoke-MprAdb $tools.Adb @('-s', $device.Id, 'logcat', '-b', 'events', '-d', '-v', 'threadtime', '-T', $StartTime, 'am_anr:I', '*:S')
    if ($crashes.ExitCode -ne 0 -or $anrs.ExitCode -ne 0) { throw 'ADB could not read the startup crash or ANR buffers.' }
    $packagePattern = [regex]::Escape($MprPackage)
    $crashLines = $crashes.Output -split '\r?\n'
    $crashPid = foreach ($line in $crashLines) {
        if ($line -match "^\S+\s+\S+\s+(\d+)\s+\d+\s+[A-Z]\s+[^:]+:\s+(?:Process:|Cmdline:|pid:.*>>>)\s*$packagePattern(?:[,\s:]|$)") { $Matches[1] }
    }
    $crashEntries = foreach ($processId in $crashPid | Sort-Object -Unique) {
        $crashLines | Where-Object { $_ -match "^\S+\s+\S+\s+$processId\s+\d+\s+[A-Z]\s+(?:AndroidRuntime|DEBUG)\s*:" }
    }
    $anrEntries = $anrs.Output -split '\r?\n' | Where-Object { $_ -match "am_anr\s*:\s*\[\d+,\s*\d+,\s*$packagePattern(?:[:,])" }
    @($crashEntries) + @($anrEntries) | Where-Object { $_ }
}

$reportPath = (New-Item -Path $ReportDirectory -ItemType Directory -Force).FullName
$summary = [ordered]@{ Mode = $Mode; Status = 'failed'; Stage = 'environment'; Package = $MprPackage; Commit = $ExpectedCommit }
$startupTime = ''
$device = $null
$signedApk = $null
if ($env:MPR_DEVICE_REPORT_ROOT) {
    $diagnosticsPath = (New-Item -Path (Join-Path $env:MPR_DEVICE_REPORT_ROOT ([DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss-fff'))) -ItemType Directory -Force).FullName
} else {
    $diagnosticsPath = $null
}

try {
    $tools = Get-MprAndroidTools
    $summary.Stage = 'device'
    $device = Resolve-MprDevice $tools.Adb $env:MPR_DEVICE_SERIAL -WaitSeconds $WaitSeconds -AllowUsb:$AllowUsb -Endpoint $Endpoint
    $summary.Transport = if ($device.Wireless) { 'Wi-Fi' } else { 'USB fallback' }
    $sdk = Get-MprDeviceProperty $tools.Adb $device.Id 'ro.build.version.sdk'
    $abis = Get-MprDeviceProperty $tools.Adb $device.Id 'ro.product.cpu.abilist'
    if ($sdk -notmatch '^\d+$' -or ([int]$sdk -lt 30 -and $device.Wireless) -or $MprAbi -cnotin ($abis -split ',')) {
        throw 'PKT110 did not report a compatible Android API level and arm64 ABI.'
    }
    $summary.AndroidApi = [int]$sdk
    $summary.InstalledVersionBefore = Get-InstalledVersion
    $summary.Detail = 'Authorized PKT110, package and ABI verified.'
    if ($Mode -eq 'Preflight') {
        $summary.Status = 'success'
        return
    }

    $summary.Stage = 'artifact'
    if (!$ArtifactDirectory -or $ExpectedCommit -cnotmatch '^[a-f0-9]{40}$') { throw 'Verified artifact directory and commit are required.' }
    $apk = Assert-MprFile (Join-Path $ArtifactDirectory 'MPR-test-arm64.apk') 'Windows APK artifact'
    $metadata = Get-Content -LiteralPath (Join-Path $ArtifactDirectory 'build.json') -Raw | ConvertFrom-Json -AsHashtable
    $info = Get-MprApkInfo $apk $tools
    if ($metadata.Commit -cne $ExpectedCommit -or $metadata.Sha256 -cne $info.Sha256 -or
        $metadata.Certificate -cne $info.Certificate -or $metadata.VersionCode -ne $info.VersionCode -or
        $info.Certificate -ceq $MprOriginalCertificate) {
        throw 'The test APK does not match its build commit, version, signer or SHA-256.'
    }
    if ($info.VersionCode -lt $summary.InstalledVersionBefore) {
        throw 'Artifact versionCode is lower than the installed version. Build a newer authorized revision.'
    }
    $summary.TargetVersion = $info.VersionCode
    if ($CaptureScreenshot -and !$diagnosticsPath) { throw 'Set the local MPR_DEVICE_REPORT_ROOT before enabling screenshots.' }

    $summary.Stage = 'signature'
    $key = Assert-MprFile $env:MPR_SIGNING_KEYSTORE 'existing MPR signing key (MPR_SIGNING_KEYSTORE)'
    $alias = if ($env:MPR_SIGNING_ALIAS) { $env:MPR_SIGNING_ALIAS } else { 'androiddebugkey' }
    # The current MPR cert was originally generated as an Android debug key.
    # apksigner reads any overridden passwords from the process environment.
    if (!$env:MPR_SIGNING_STORE_PASS) { $env:MPR_SIGNING_STORE_PASS = 'android' }
    if (!$env:MPR_SIGNING_KEY_PASS) { $env:MPR_SIGNING_KEY_PASS = 'android' }
    $signedPath = Join-Path $ArtifactDirectory 'MPR-local-signed.apk'
    if (Test-Path -LiteralPath $signedPath) { throw 'An existing signed output was found. Use a fresh artifact directory.' }
    $signedApk = $signedPath
    $sign = @('sign', '--ks', $key, '--ks-key-alias', $alias, '--ks-pass', 'env:MPR_SIGNING_STORE_PASS',
        '--key-pass', 'env:MPR_SIGNING_KEY_PASS', '--v4-signing-enabled', 'false', '--out', $signedApk, $apk)
    $signOutput = & $tools.ApkSigner @sign 2>&1
    if ($LASTEXITCODE -ne 0) { throw 'Local APK signing failed. Check key path, alias and passwords in the interactive runner account.' }
    $signed = Get-MprApkInfo $signedApk $tools
    if ($signed.Certificate -cne $MprOriginalCertificate -or $signed.VersionCode -ne $info.VersionCode) {
        throw 'The locally signed APK did not match the original MPR signer or artifact version.'
    }
    $summary.SignedApkSha256 = $signed.Sha256

    $summary.Stage = 'install'
    if (!(Confirm-MprDevice $tools.Adb $device.Id $env:MPR_DEVICE_SERIAL 'PKT110')) {
        throw 'PKT110 disconnected or changed identity before install. Re-run preflight after reconnecting.'
    }
    $result = Invoke-MprAdb $tools.Adb @('-s', $device.Id, 'install', '-r', $signedApk) 220
    if ($result.ExitCode -ne 0 -or $result.Output -notmatch '(?m)^Success\s*$') {
        $combined = $result.Output + $result.ErrorOutput
        if ($diagnosticsPath) { $combined | Set-Content -LiteralPath (Join-Path $diagnosticsPath 'install.log') }
        if ($combined -match 'INSTALL_FAILED_UPDATE_INCOMPATIBLE') { throw 'Android rejected the APK because the installed signature is incompatible.' }
        if ($combined -match '\b(INSTALL_FAILED_[A-Z0-9_]+)\b') { throw "Android install failed: $($Matches[1])." }
        throw 'ADB install failed or the connection dropped. Check the device before retrying.'
    }
    $summary.InstalledVersionAfter = Get-InstalledVersion
    if ($summary.InstalledVersionAfter -ne $info.VersionCode) { throw 'The installed version did not match the artifact.' }

    $summary.Stage = 'launch'
    $clock = Invoke-MprAdb $tools.Adb @('-s', $device.Id, 'shell', 'date "+%m-%d %H:%M:%S.000"')
    $startupTime = $clock.Output.Trim()
    if ($clock.ExitCode -ne 0 -or $startupTime -cnotmatch '^\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.000$') {
        throw 'Cannot record the device time needed for crash diagnostics.'
    }
    $activity = "$MprPackage/$MprActivity"
    $launch = Invoke-MprAdb $tools.Adb @('-s', $device.Id, 'shell', 'am', 'start', '-W', '-n', $activity) 35
    if ($launch.ExitCode -ne 0 -or $launch.Output -notmatch '(?m)^Status:\s*ok\s*$') {
        if ($diagnosticsPath) { ($launch.Output + $launch.ErrorOutput) | Set-Content -LiteralPath (Join-Path $diagnosticsPath 'launch.log') }
        throw 'Android did not report a successful MPR launch.'
    }

    $summary.Stage = 'startup smoke test'
    $resumed = $false
    $stableSince = [DateTime]::MaxValue
    $activityPattern = [regex]::Escape($activity)
    $deadline = [DateTime]::UtcNow.AddSeconds(30)
    do {
        $tasks = Invoke-MprAdb $tools.Adb @('-s', $device.Id, 'shell', 'dumpsys', 'activity', 'activities')
        $pids = Invoke-MprAdb $tools.Adb @('-s', $device.Id, 'shell', 'pidof', $MprPackage)
        $resumed = $tasks.ExitCode -eq 0 -and $pids.ExitCode -eq 0 -and $pids.Output.Trim() -match '^\d+(?:\s+\d+)*$' -and
            $tasks.Output -match "(?m)(?:topResumedActivity|mResumedActivity|ResumedActivity)\b[^\r\n]*$activityPattern(?:\s|\})"
        if (!$resumed) { $stableSince = [DateTime]::MaxValue }
        elseif ($stableSince -eq [DateTime]::MaxValue) { $stableSince = [DateTime]::UtcNow }
        if (([DateTime]::UtcNow - $stableSince).TotalSeconds -ge 8) { break }
        Start-Sleep -Seconds 2
    } while ([DateTime]::UtcNow -lt $deadline)
    if (!$resumed -or ([DateTime]::UtcNow - $stableSince).TotalSeconds -lt 8) {
        throw 'MPR did not remain in the foreground. Unlock PKT110 and check for Android permission dialogs or a startup crash.'
    }
    $events = @(Get-MprStartupEvents $startupTime)
    $summary.StartupCrashOrAnr = [bool]$events.Count
    if ($events.Count) { throw 'MPR recorded an app crash or ANR during startup.' }

    if ($CaptureScreenshot) {
        $summary.Stage = 'screenshot'
        $screenshot = Join-Path $diagnosticsPath 'startup.png'
        $shot = Invoke-MprAdb $tools.Adb @('-s', $device.Id, 'exec-out', 'screencap', '-p') -BinaryOutput $screenshot
        if ($shot.ExitCode -ne 0 -or (Get-Item -LiteralPath $screenshot).Length -le 8) { throw 'Local screenshot could not be captured.' }
        $summary.ScreenshotSavedLocally = $true
    }
    $summary.Status = 'success'
    $summary.Detail = 'Updated in place. Launcher remained in the foreground and no MPR crash or ANR was detected during the startup window.'
} catch {
    $summary.Detail = $_.Exception.Message
    throw
} finally {
    if ($startupTime -and $summary.Status -ne 'success') {
        try {
            $events = @(Get-MprStartupEvents $startupTime)
            $summary.StartupCrashOrAnr = [bool]$events.Count
            if ($events.Count -and $diagnosticsPath) { $events | Set-Content -LiteralPath (Join-Path $diagnosticsPath 'startup-crashes.log') }
        } catch {
            $summary.StartupDiagnostics = 'unavailable'
        }
    }
    if ($signedApk -and (Test-Path -LiteralPath $signedApk)) { Remove-Item -LiteralPath $signedApk }
    $summary | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $reportPath 'result.json') -Encoding utf8
    if ($env:GITHUB_STEP_SUMMARY) {
        "MPR $Mode — $($summary.Status) at $($summary.Stage). See result.json for details." | Add-Content -LiteralPath $env:GITHUB_STEP_SUMMARY
    }
    Write-Host "MPR $Mode — $($summary.Status) at $($summary.Stage). $($summary.Detail)"
}
