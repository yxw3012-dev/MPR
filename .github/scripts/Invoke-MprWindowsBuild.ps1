param(
    [ValidateSet('Validate', 'Test', 'Package')][string]$Mode = 'Validate',
    [string]$OutputDirectory
)
. (Join-Path $PSScriptRoot 'MprAndroid.ps1')

$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$hostDirectory = Join-Path $root $MprHostPath
$tools = Get-MprAndroidTools
if (!$env:MPR_AAR_DIR -or !$env:MPR_NATIVE_DIR) { throw 'Set MPR_AAR_DIR and MPR_NATIVE_DIR in the runner shell.' }
$mediaInput = Join-Path (Split-Path -Parent $env:MPR_AAR_DIR) 'src/main'
$inputs = @(
    @{ Root = $env:MPR_AAR_DIR; Path = 'mpvlib.aar'; Checkout = 'app/libs/mpvlib.aar'; Sha = 'ec92e628586ebdc854bee571600ee43e8b41a89801dd539a6064bd4e74fbaa85' }
    @{ Root = $env:MPR_AAR_DIR; Path = 'quickjs-kt-android-1.0.5-nuvio.aar'; Checkout = 'app/libs/quickjs-kt-android-1.0.5-nuvio.aar'; Sha = '7bbafcaf3c94feac4a329c9861f5ffc1bf470841a28a34c3c305f801cb7948ab' }
    @{ Root = $env:MPR_NATIVE_DIR; Path = 'app/arm64-v8a/libqjs.so'; Sha = '84ef6d016d73e31e373fd279c1cf0056f7f7179d0a4c90c3e4d6781025664bea' }
    @{ Root = $env:MPR_NATIVE_DIR; Path = 'app/arm64-v8a/libytdl.so'; Sha = 'ad49a97a2d48ddd472d388722719e1d216d521642ea8f1e4c19fd11f81b66abc' }
    @{ Root = $env:MPR_NATIVE_DIR; Path = 'subtitle/arm64-v8a/libmedia3_subtitle_libass.so'; Sha = '05f09f68e5943b42b875717223f6632067137169f50e3e1c09afe9ab70216725' }
    @{ Root = $mediaInput; Path = 'jniLibs/arm64-v8a/libffmpeg_exec.so'; Checkout = 'app/src/main/jniLibs/arm64-v8a/libffmpeg_exec.so'; Sha = '9085507b0dc32643b4d6d084a7e7d3469ef17907a7ba15c22d3997ed09c932aa' }
    @{ Root = $mediaInput; Path = 'jniLibs/arm64-v8a/libffprobe_exec.so'; Checkout = 'app/src/main/jniLibs/arm64-v8a/libffprobe_exec.so'; Sha = 'd8e929fcb2b3b5a1a7c8dc234f6d98834eaf8ff2ce408a85060a470b243e0bb5' }
    @{ Root = $mediaInput; Path = 'jniLibs/arm64-v8a/libpython.so'; Checkout = 'app/src/main/jniLibs/arm64-v8a/libpython.so'; Sha = 'e41982d1d30ec6de8a2e71b4cb46d67849ee00e85a78685064a1573e2d610d90' }
    @{ Root = $mediaInput; Path = 'assets/ytdl/python313.zip'; Checkout = 'app/src/main/assets/ytdl/python313.zip'; Sha = '70a211bcd992c9e82d44bf538033cb96c90ac5164b06dcc4db459c47ab3ca0a4' }
)
foreach ($inputFile in $inputs) {
    $path = Assert-MprFile (Join-Path $inputFile.Root $inputFile.Path) $inputFile.Path
    $actual = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash
    if ($actual -ne $inputFile.Sha) { throw "SHA-256 mismatch for $($inputFile.Path)." }
}
$sourceArchive = Assert-MprFile $env:MPR_SOURCE_ARCHIVE 'offline source archive (MPR_SOURCE_ARCHIVE)'
if ((Get-FileHash -LiteralPath $sourceArchive -Algorithm SHA256).Hash -ne '461bd9657b2c420be9fcd9fa730867d1a8b3c259c1ba5b2741e5b991e854444c') {
    throw 'SHA-256 mismatch for the existing offline source archive.'
}

if ($Mode -eq 'Validate') {
    $java = & $tools.Java -version 2>&1
    if ($LASTEXITCODE -ne 0 -or !($java -match 'version "17[.]')) { throw 'Java 17 is required.' }
    $gradle = & $tools.Gradle --version 2>&1
    if ($LASTEXITCODE -ne 0 -or !($gradle -match '^Gradle 9\.6\.0$')) { throw 'Gradle 9.6.0 is required.' }
    & $tools.Adb version
    if ($LASTEXITCODE -ne 0) { throw 'ADB failed to start.' }
    git --version
    if ($LASTEXITCODE -ne 0) { throw 'Git must be on PATH for the runner account.' }
    Write-Host 'Windows x64, Java 17, Gradle 9.6.0, SDK 36/37 and pinned APK inputs verified.'
    return
}

if (!$OutputDirectory) { throw 'Specify a fresh output directory for test and package stages.' }
$destination = (New-Item -Path $OutputDirectory -ItemType Directory -Force).FullName
$testKey = Join-Path $destination 'temporary-ci.keystore'
if ($Mode -eq 'Test') {
    if (Test-Path -LiteralPath $testKey) { throw 'A previous CI keystore exists. Use a fresh output directory.' }
    foreach ($inputFile in $inputs | Where-Object { $_.ContainsKey('Checkout') }) {
        $from = (Resolve-Path -LiteralPath (Join-Path $inputFile.Root $inputFile.Path)).Path
        $target = Join-Path $hostDirectory $inputFile.Checkout
        if ($from -eq $target) { throw 'Run CI in a separate checkout from the preserved input files.' }
        New-Item -ItemType Directory -Path (Split-Path -Parent $target) -Force | Out-Null
        Copy-Item -LiteralPath $from -Destination $target -Force
    }
    $asset = Join-Path $hostDirectory 'app/src/mediaSpace/assets/legal/MPR-source.zip'
    if ($sourceArchive -eq $asset) { throw 'Run CI in a separate checkout from the preserved source archive.' }
    Copy-Item -LiteralPath $sourceArchive -Destination $asset -Force

    # This newly generated key is only valid for disposable Android test installs.
    $keyArgs = @('-genkeypair', '-keystore', $testKey, '-storetype', 'PKCS12', '-alias', 'androiddebugkey',
        '-storepass', 'android', '-keypass', 'android', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '30', '-dname', 'CN=MPR CI test key')
    & $tools.Keytool @keyArgs
    if ($LASTEXITCODE -ne 0) { throw 'Could not create the temporary APK test key.' }
}

$build = Join-Path $root 'build-mpr.ps1'
$env:MPR_CI_KEYSTORE = Assert-MprFile $testKey 'temporary CI signing key from the Test stage'
if ($Mode -eq 'Test') {
    & $build -Ci -Offline:($env:MPR_GRADLE_OFFLINE -eq '1') -Task ':app:testStandardMediaSpaceUnitTest', ':subtitle-libass:testDebugUnitTest'
    return
}

try {
    & $build -Ci -Offline:($env:MPR_GRADLE_OFFLINE -eq '1') -Task ':app:assembleStandardMediaSpace'
    $apkDirectory = Join-Path $hostDirectory 'app/build/outputs/apk/standard/mediaSpace'
    $output = Get-Content -LiteralPath (Join-Path $apkDirectory 'output-metadata.json') -Raw | ConvertFrom-Json
    $split = @($output.elements | Where-Object { $_.filters | Where-Object { $_.filterType -eq 'ABI' -and $_.value -eq $MprAbi } })
    if ($split.Count -ne 1 -or $split[0].outputFile -cnotmatch '^[\w.-]+\.apk$') { throw 'Expected exactly one arm64-v8a APK output.' }
    $apk = Join-Path $apkDirectory $split[0].outputFile
    $info = Get-MprApkInfo $apk $tools
    if ($info.Certificate -ceq $MprOriginalCertificate) { throw 'Original-signed APKs must stay out of the test artifact.' }

    $zip = [IO.Compression.ZipFile]::OpenRead($apk)
    try {
        foreach ($library in @('libmpv.so', 'libqjs.so', 'libytdl.so', 'libmedia3_subtitle_libass.so',
            'libffmpeg_exec.so', 'libffprobe_exec.so', 'libpython.so')) {
            if (!$zip.GetEntry("lib/$MprAbi/$library")) { throw "APK does not include $library." }
        }
        foreach ($asset in @('assets/legal/MPR-source.zip', 'assets/ytdl/python313.zip')) {
            if (!$zip.GetEntry($asset)) { throw "APK does not include $asset." }
        }
    } finally {
        $zip.Dispose()
    }

    $artifact = (New-Item -Path (Join-Path $destination 'artifact') -ItemType Directory -Force).FullName
    Copy-Item -LiteralPath $apk -Destination (Join-Path $artifact 'MPR-test-arm64.apk') -Force
    $info.Commit = (git -C $root rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0 -or $info.Commit -cnotmatch '^[a-f0-9]{40}$') { throw 'Cannot identify the built commit.' }
    $info | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $artifact 'build.json') -Encoding utf8
    if ($env:GITHUB_STEP_SUMMARY) {
        "MPR test APK: $($info.VersionName) ($($info.VersionCode)), $MprAbi. SHA-256: $($info.Sha256)" |
            Add-Content -LiteralPath $env:GITHUB_STEP_SUMMARY
    }
} finally {
    Remove-Item -LiteralPath $testKey -ErrorAction SilentlyContinue
    Remove-Item Env:MPR_CI_KEYSTORE -ErrorAction SilentlyContinue
}
