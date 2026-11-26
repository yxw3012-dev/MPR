function Invoke-MprAdb {
    param([string]$Adb, [string[]]$Arguments, [int]$Seconds = 15, [string]$BinaryOutput)
    $start = [Diagnostics.ProcessStartInfo]::new($Adb)
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    foreach ($argument in $Arguments) { $start.ArgumentList.Add($argument) }
    $process = [Diagnostics.Process]::Start($start)
    $stream = $null
    try {
        $stderr = $process.StandardError.ReadToEndAsync()
        if ($BinaryOutput) {
            $stream = [IO.File]::Open($BinaryOutput, [IO.FileMode]::CreateNew)
            $stdout = $process.StandardOutput.BaseStream.CopyToAsync($stream)
        } else {
            $stdout = $process.StandardOutput.ReadToEndAsync()
        }
        if (!$process.WaitForExit($Seconds * 1000)) {
            $process.Kill()
            throw "ADB command timed out after $Seconds seconds."
        }
        $output = $stdout.GetAwaiter().GetResult()
        $errorText = $stderr.GetAwaiter().GetResult()
        @{
            ExitCode = $process.ExitCode
            Output = [string]$output
            ErrorOutput = $errorText
        }
    } finally {
        if ($stream) { $stream.Dispose() }
        $process.Dispose()
    }
}

function Get-MprDeviceProperty {
    param([string]$Adb, [string]$Transport, [string]$Property)
    $result = Invoke-MprAdb $Adb @('-s', $Transport, 'shell', 'getprop', $Property)
    if ($result.ExitCode -eq 0) { $result.Output.Trim() }
}

function Confirm-MprDevice {
    param([string]$Adb, [string]$Transport, [string]$HardwareSerial, [string]$Model)
    $actualSerial = Get-MprDeviceProperty $Adb $Transport 'ro.serialno'
    $actualModel = Get-MprDeviceProperty $Adb $Transport 'ro.product.model'
    $state = Invoke-MprAdb $Adb @('-s', $Transport, 'get-state')
    $state.ExitCode -eq 0 -and $state.Output.Trim() -ceq 'device' -and $actualSerial -ceq $HardwareSerial -and $actualModel -ceq $Model
}

function Resolve-MprDevice {
    param(
        [string]$Adb, [string]$HardwareSerial, [string]$Model = 'PKT110',
        [ValidateRange(0, 180)][int]$WaitSeconds = 35, [switch]$AllowUsb, [string]$Endpoint
    )
    if ($HardwareSerial -cnotmatch '^[A-Za-z0-9._-]{4,80}$') {
        throw 'Set MPR_DEVICE_SERIAL to the verified hardware ro.serialno of PKT110.'
    }
    $endpointPattern = '^(?:[A-Za-z0-9.-]+|\[[0-9A-Fa-f:%]+\]):[1-9][0-9]{0,4}$'
    if ($Endpoint -and $Endpoint -cnotmatch $endpointPattern) {
        throw 'Supply the current Wireless debugging host:port, using brackets for IPv6.'
    }
    $servicePattern = '^adb-' + [regex]::Escape($HardwareSerial) + '-[A-Za-z0-9_-]+(?:\._adb-tls-connect\._tcp\.?)?$'
    $deadline = [DateTime]::UtcNow.AddSeconds($WaitSeconds)
    $attemptedDiscovery = $false
    $knownAddresses = @($Endpoint)
    $sawAuthorizationProblem = $false
    while ($true) {
        $list = Invoke-MprAdb $Adb @('devices', '-l')
        if ($list.ExitCode -ne 0) { throw 'ADB could not list devices. Check platform-tools and the local ADB server.' }
        $usb = $null
        foreach ($line in ($list.Output -split '\r?\n')) {
            if ($line -notmatch '^(\S+)\s+(device|offline|unauthorized)(?:\s+(.*))?$') { continue }
            $id, $state, $metadata = $Matches[1], $Matches[2], [string]$Matches[3]
            $modelField = '(?:^|\s)model:' + [regex]::Escape(($Model -replace ' ', '_')) + '(?:\s|$)'
            $wireless = $id -cmatch $servicePattern -or $id -cmatch $endpointPattern
            $targetCandidate = $id -ceq $HardwareSerial -or $id -cmatch $servicePattern -or
                ($id -cin $knownAddresses) -or ($wireless -and $metadata -cmatch $modelField)
            if (!$targetCandidate) { continue }
            if ($state -ne 'device') { $sawAuthorizationProblem = $true; continue }
            if (!$wireless -and !$AllowUsb) { continue }
            if (!(Confirm-MprDevice $Adb $id $HardwareSerial $Model)) { continue }
            $device = [pscustomobject]@{ Id = $id; Wireless = $wireless }
            if ($wireless) { return $device }
            $usb = $device
        }

        if ($attemptedDiscovery -and [DateTime]::UtcNow -ge $deadline) {
            if ($usb) { return $usb }
            break
        }

        $discovery = Invoke-MprAdb $Adb @('mdns', 'services')
        $addresses = foreach ($line in ($discovery.Output -split '\r?\n')) {
            if ($line -match '^\s*(\S+)\s+_adb-tls-connect\._tcp\.?\s+(\S+)\s*$') {
                $instance, $address = $Matches[1], $Matches[2]
                if ($instance -cmatch $servicePattern -and $address -cmatch $endpointPattern) { $address }
            }
        }
        $knownAddresses = @($knownAddresses + @($addresses) | Where-Object { $_ } | Sort-Object -Unique)
        foreach ($address in $knownAddresses) {
            try {
                $connection = Invoke-MprAdb $Adb @('connect', $address) 8
                if ($connection.Output + $connection.ErrorOutput -match 'authenticat|unauthorized') { $sawAuthorizationProblem = $true }
            } catch {
                Write-Verbose 'ADB timed out or failed while reconnecting to a configured wireless endpoint.'
            }
        }
        $attemptedDiscovery = $true
        if ([DateTime]::UtcNow -lt $deadline) { Start-Sleep -Seconds 2 }
    }

    if ($sawAuthorizationProblem) {
        throw 'PKT110 is offline or unauthorized. Unlock it, enable Wireless debugging and check the paired workstation, then retry.'
    }
    throw 'The authorized PKT110 is unreachable. Check Wi-Fi and mDNS or specify the current connection endpoint. Deployment paused.'
}
