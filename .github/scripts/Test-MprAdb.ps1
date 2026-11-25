$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'MprAdb.ps1')

$script:adbDevices = ''
$script:mdnsServices = ''
$script:connected = $false
$script:connections = [System.Collections.Generic.List[string]]::new()
$script:serialForEndpoint = 'PKT110ABCDEF'
$expectedSerial = 'PKT110ABCDEF'

function Invoke-MprAdb {
    param([string]$Adb, [string[]]$Arguments, [int]$Seconds)
    $result = switch ($Arguments[0]) {
        'devices' {
            if ($script:connected) { "192.0.2.25:45123 device model:PKT110" } else { $script:adbDevices }
        }
        'mdns' { $script:mdnsServices }
        'connect' {
            $script:connections.Add($Arguments[1])
            if ($Arguments[1] -ceq '192.0.2.25:45123') { $script:connected = $true }
            'connected'
        }
        '-s' {
            switch ($Arguments[-1]) {
                'ro.serialno' {
                    if ($Arguments[1] -ceq $expectedSerial) { $expectedSerial } else { $script:serialForEndpoint }
                }
                'ro.product.model' { 'PKT110' }
                'get-state' { 'device' }
                default { throw 'Unexpected device property in the ADB mock.' }
            }
        }
        default { throw 'Unexpected command in the ADB mock.' }
    }
    @{ Output = [string]$result; ExitCode = 0; ErrorOutput = '' }
}

function Expect-Rejection {
    param([scriptblock]$Action, [string]$Message)
    try { & $Action | Out-Null } catch {
        if ($_.Exception.Message -like "*$Message*") { return }
        throw
    }
    throw "Expected a rejection containing '$Message'."
}

$script:adbDevices = "$expectedSerial device model:PKT110"
$script:mdnsServices = @"
adb-UNRELATED-xyz _adb-tls-connect._tcp. 192.0.2.99:41111
adb-$expectedSerial-pair _adb-tls-pairing._tcp. 192.0.2.25:52123
adb-$expectedSerial-new _adb-tls-connect._tcp. 192.0.2.25:45123
"@
$selected = Resolve-MprDevice 'fake-adb' $expectedSerial -WaitSeconds 0
if (!$selected.Wireless -or $selected.Id -cne '192.0.2.25:45123' -or
    $script:connections.Count -ne 1 -or $script:connections[0] -cne '192.0.2.25:45123') {
    throw 'Expected automatic reconnect to the authorized serial and current TLS connect port only.'
}
$script:connected = $false
$script:mdnsServices = ''
Expect-Rejection { Resolve-MprDevice 'fake-adb' $expectedSerial -WaitSeconds 0 } 'unreachable'
$selected = Resolve-MprDevice 'fake-adb' $expectedSerial -WaitSeconds 0 -AllowUsb
if ($selected.Wireless -or $selected.Id -cne $expectedSerial) { throw 'USB must require explicit fallback and match the authorized serial.' }

$script:adbDevices = '192.0.2.25:45123 device model:PKT110'
$script:serialForEndpoint = 'WRONGSERIAL'
Expect-Rejection { Resolve-MprDevice 'fake-adb' $expectedSerial -WaitSeconds 0 } 'unreachable'

$script:adbDevices = "adb-$expectedSerial-known._adb-tls-connect._tcp offline"
Expect-Rejection { Resolve-MprDevice 'fake-adb' $expectedSerial -WaitSeconds 0 } 'offline or unauthorized'
$script:adbDevices = ''
$script:serialForEndpoint = $expectedSerial
$selected = Resolve-MprDevice 'fake-adb' $expectedSerial -WaitSeconds 0 -Endpoint '192.0.2.25:45123'
if (!$selected.Wireless) { throw 'Expected explicit endpoint fallback to retain hardware identity checks.' }
Expect-Rejection { Resolve-MprDevice 'fake-adb' $expectedSerial -WaitSeconds 0 -Endpoint 'missing-port' } 'host:port'
Write-Host 'ADB selection tests passed. No device commands were executed.'
