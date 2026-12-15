param([string]$OutputFile)

function Get-SmartDriveSwitch {
    $managed = @(Get-VMNetworkAdapter -ManagementOS -ErrorAction Stop | ForEach-Object { $_.SwitchName })
    $links = @(Get-NetAdapter -ErrorAction Stop | Where-Object Status -EQ 'Up')
    foreach ($item in Get-VMSwitch -ErrorAction Stop) {
        if ($item.SwitchType -ne 'External' -or $item.Name -notin $managed -or
            $item.Name -match '[*?\[\]\r\n]' -or $item.Name.Trim() -ne $item.Name) { continue }
        $adapters = @($item.NetAdapterInterfaceDescription) + @($item.NetAdapterInterfaceDescriptions)
        if ($links | Where-Object { $_.InterfaceDescription -in $adapters }) { $item.Name }
    }
}

function Get-SmartDriveFreeAdapter {
    $used = @(Get-VMSwitch -ErrorAction Stop | ForEach-Object {
        $_.NetAdapterInterfaceDescription
        $_.NetAdapterInterfaceDescriptions
    })
    foreach ($nic in Get-NetAdapter -Physical -ErrorAction Stop) {
        if ($nic.Status -ne 'Up' -or $nic.InterfaceType -ne 6 -or !$nic.InterfaceGuid -or
            !$nic.InterfaceDescription -or $nic.InterfaceDescription -in $used -or
            $nic.Name -match '[*?\[\]|\r\n]' -or $nic.Name.Trim() -ne $nic.Name) { continue }
        $binding = @(Get-NetAdapterBinding -Name $nic.Name -ComponentID vms_pp -ErrorAction Stop)
        if ($binding.Count -eq 1 -and $binding[0].Enabled -eq $false) { $nic }
    }
}

function New-SmartDriveHostSwitch {
    [CmdletBinding(SupportsShouldProcess)]
    param([Parameter(Mandatory)][string]$SwitchName, [Parameter(Mandatory)][string]$AdapterName,
          [Parameter(Mandatory)][guid]$AdapterId)
    if (Get-VMSwitch -ErrorAction Stop | Where-Object Name -EQ $SwitchName) {
        throw "Switch $SwitchName already exists. Refresh the network list and select an existing switch or change the VM name."
    }
    $nic = @(Get-SmartDriveFreeAdapter | Where-Object {
        $_.Name -eq $AdapterName -and [guid]$_.InterfaceGuid -eq $AdapterId
    })
    if ($nic.Count -ne 1) { throw 'The selected Ethernet adapter changed or is already in use. Refresh the network list.' }
    if (!$PSCmdlet.ShouldProcess($AdapterName, "Create external Hyper-V switch $SwitchName with host access")) { return }
    $created = New-VMSwitch -Name $SwitchName -NetAdapterName $AdapterName -AllowManagementOS $true -ErrorAction Stop
    if ($created.Name -ne $SwitchName -or $created.SwitchType -ne 'External') {
        throw 'Unexpected switch result. Inspect Hyper-V Manager before retrying.'
    }
    # Windows may need time to bring the physical link and management adapter back up.
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        if ($SwitchName -in @(Get-SmartDriveSwitch)) { return }
        Start-Sleep -Seconds 1
    }
    throw "Created $SwitchName but could not verify the link and host adapter. Check host connectivity and refresh before retrying. The switch was retained."
}

if ($OutputFile) {
    $ErrorActionPreference = 'Stop'
    try {
        $names = @(Get-SmartDriveSwitch | Sort-Object -Unique)
        [IO.File]::WriteAllLines($OutputFile,[string[]]$names,[Text.Encoding]::UTF8)
        $free = @(Get-SmartDriveFreeAdapter | ForEach-Object { ([guid]$_.InterfaceGuid).ToString() + '|' + $_.Name })
        [IO.File]::WriteAllLines("$OutputFile.adapters",[string[]]$free,[Text.Encoding]::UTF8)
    } catch { exit 1 }
}
