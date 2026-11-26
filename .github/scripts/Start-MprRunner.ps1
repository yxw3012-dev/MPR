param(
    [Parameter(Mandatory)][string]$RunnerDirectory,
    [Parameter(Mandatory)][string]$MprWorkspace,
    [string]$GradleLauncher,
    [uri]$Proxy,
    [switch]$DirectArtifactStorage,
    [switch]$Offline
)
. (Join-Path $PSScriptRoot 'MprAndroid.ps1')

$runner = Assert-MprFile (Join-Path $RunnerDirectory 'run.cmd') 'GitHub Actions Runner'
$null = Assert-MprFile (Join-Path $RunnerDirectory '.runner') 'runner registration'
$workspace = (Resolve-Path -LiteralPath $MprWorkspace).Path
$env:JAVA_HOME = Join-Path $workspace 'work/toolchains/jdk-17.0.21.0.2+1'
$env:ANDROID_HOME = Join-Path $workspace 'work/android-sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
if (!$GradleLauncher) {
    $GradleLauncher = Join-Path $env:USERPROFILE '.gradle/wrapper/dists/gradle-9.6.0-bin/42k10rwplmzkhuboz9kdazi7s/gradle-9.6.0/bin/gradle.bat'
}
$env:GRADLE_USER_HOME = Join-Path $workspace 'work/mpr-runner-gradle'
$env:TEMP = Join-Path $workspace 'work/mpr-runner-temp'
$env:TMP = $env:TEMP
foreach ($directory in @($env:GRADLE_USER_HOME, $env:TEMP)) {
    if ($directory -cnotmatch '\A[\x20-\x7E]+\z') {
        throw 'Use an ASCII-only workspace path so JDK 17 can load Gradle worker argument files on Windows.'
    }
    New-Item -ItemType Directory -Path $directory -Force | Out-Null
}
if ($Proxy) {
    if ($Proxy.Scheme -ne 'http' -or $Proxy.UserInfo -or $Proxy.AbsolutePath -ne '/' -or $Proxy.Query) {
        throw 'Specify an HTTP proxy endpoint without credentials, path or query.'
    }
    $env:HTTPS_PROXY = $Proxy.AbsoluteUri
    $env:HTTP_PROXY = $Proxy.AbsoluteUri
    $env:MPR_GRADLE_PROXY_HOST = $Proxy.DnsSafeHost
    $env:MPR_GRADLE_PROXY_PORT = [string]$Proxy.Port
}
if ($DirectArtifactStorage) {
    $env:NO_PROXY = (@($env:NO_PROXY -split ',') + @('.blob.core.windows.net', 'results-receiver.actions.githubusercontent.com') | Where-Object { $_ } | Select-Object -Unique) -join ','
}
$env:MPR_GRADLE = $GradleLauncher
$env:MPR_NATIVE_DIR = Join-Path $workspace 'work/native-prebuilt'
$env:MPR_AAR_DIR = Join-Path $workspace "$MprHostPath/app/libs"
$env:MPR_SOURCE_ARCHIVE = Join-Path $workspace "$MprHostPath/app/src/mediaSpace/assets/legal/MPR-source.zip"
$env:MPR_GRADLE_OFFLINE = if ($Offline) { '1' } else { '0' }
if (!$env:MPR_DEVICE_REPORT_ROOT) {
    $env:MPR_DEVICE_REPORT_ROOT = Join-Path $workspace 'outputs/mpr-automation/pkt110'
}
$pwshDirectory = Split-Path -Parent (Get-Process -Id $PID).Path
$env:PATH = "$pwshDirectory;$(Join-Path $env:ANDROID_HOME 'platform-tools');$env:PATH"

& (Join-Path $PSScriptRoot 'Invoke-MprWindowsBuild.ps1') -Mode Validate
& $runner
if ($LASTEXITCODE -ne 0) { throw "Runner terminated with exit code $LASTEXITCODE. Check its _diag directory." }
