Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false

$MprPackage = 'app.infinity.mpvz.figmapreview'
$MprActivity = 'app.infinity.mpvz.integration.MediaSpaceActivity'
$MprAbi = 'arm64-v8a'
$MprOriginalCertificate = 'a3ed331934b572bb24da42d720f66187c33ddee8ed78f938e804d7f3e023a4a1'
$MprHostPath = 'work/source/Mpv-infinity-2.1.5'

function Assert-MprFile {
    param([string]$Path, [string]$Description)
    if (!$Path -or !(Test-Path -LiteralPath $Path -PathType Leaf)) {
        throw "Missing $Description. Check the local runner configuration."
    }
    (Resolve-Path -LiteralPath $Path).Path
}

function Get-MprAndroidTools {
    if (!$IsWindows -or [Runtime.InteropServices.RuntimeInformation]::OSArchitecture -ne 'X64') {
        throw 'MPR device automation requires Windows x64 and PowerShell 7.'
    }
    if (!$env:ANDROID_HOME -or !$env:JAVA_HOME) {
        throw 'Set ANDROID_HOME and JAVA_HOME in the interactive runner shell.'
    }
    if ($env:ANDROID_SDK_ROOT -and $env:ANDROID_SDK_ROOT -ne $env:ANDROID_HOME) {
        throw 'ANDROID_SDK_ROOT and ANDROID_HOME point to different directories.'
    }

    $buildTools = Join-Path $env:ANDROID_HOME 'build-tools/36.0.0'
    foreach ($platform in @('android-36', 'android-37.0')) {
        $null = Assert-MprFile (Join-Path $env:ANDROID_HOME "platforms/$platform/android.jar") "SDK platform $platform"
    }

    @{
        Java = Assert-MprFile (Join-Path $env:JAVA_HOME 'bin/java.exe') 'JDK'
        Keytool = Assert-MprFile (Join-Path $env:JAVA_HOME 'bin/keytool.exe') 'JDK keytool'
        Gradle = Assert-MprFile $env:MPR_GRADLE 'Gradle launcher (MPR_GRADLE)'
        Adb = Assert-MprFile (Join-Path $env:ANDROID_HOME 'platform-tools/adb.exe') 'ADB'
        Aapt = Assert-MprFile (Join-Path $buildTools 'aapt2.exe') 'AAPT2'
        ApkSigner = Assert-MprFile (Join-Path $buildTools 'apksigner.bat') 'apksigner'
    }
}

function Get-MprApkInfo {
    param([string]$Apk, [hashtable]$Tools)
    $badging = & $Tools.Aapt dump badging $Apk 2>&1
    if ($LASTEXITCODE -ne 0) { throw 'AAPT2 could not read the APK metadata.' }
    $line = $badging | Where-Object { $_ -match '^package:' } | Select-Object -First 1
    if ($line -notmatch "^package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'") {
        throw 'APK package or version metadata could not be parsed.'
    }
    $package, $code, $name = $Matches[1], [long]$Matches[2], $Matches[3]
    $native = @($badging | Where-Object { $_ -match '^native-code:' })
    if ($package -cne $MprPackage -or $native.Count -ne 1 -or $native[0].Trim() -cne "native-code: '$MprAbi'") {
        throw 'APK package or CPU ABI does not match the MPR deployment configuration.'
    }
    if (!($badging | Where-Object { $_ -like "launchable-activity: name='$MprActivity'*" })) {
        throw 'The MPR launch activity is missing from the APK.'
    }
    $certificates = & $Tools.ApkSigner verify --print-certs $Apk 2>&1
    if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed.' }
    $signers = @($certificates | Select-String '^\s*Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9]{64})\s*$')
    if ($signers.Count -ne 1) { throw 'Expected exactly one verified APK signer.' }
    @{
        Package = $package
        VersionCode = $code
        VersionName = $name
        Certificate = $signers[0].Matches[0].Groups[1].Value.ToLowerInvariant()
        Sha256 = (Get-FileHash -LiteralPath $Apk -Algorithm SHA256).Hash.ToLowerInvariant()
    }
}
