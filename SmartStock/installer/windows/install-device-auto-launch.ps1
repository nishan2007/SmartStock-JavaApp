param([Parameter(Mandatory = $true)][string]$AppDirectory, [switch]$Remove)

$ErrorActionPreference = 'Stop'
$TaskName = 'SmartStockDeviceAutoLaunch'
$LaunchArgument = '--device-auto-launch'
$AppDirectory = [IO.Path]::GetFullPath($AppDirectory).TrimEnd('\')
$Launcher = Join-Path $AppDirectory 'SmartStock.exe'

if ($Remove) {
    $task = Get-ScheduledTask -TaskName $TaskName -TaskPath '\' -ErrorAction SilentlyContinue
    if ($task.Actions.Execute -eq $Launcher -and $task.Actions.Arguments -eq $LaunchArgument) {
        Unregister-ScheduledTask -TaskName $TaskName -TaskPath '\' -Confirm:$false
    }
    return
}

$programFiles = [Environment]::GetFolderPath('ProgramFiles').TrimEnd('\')
if (-not $AppDirectory.StartsWith($programFiles + '\', [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Automatic launch requires a protected Program Files installation.'
}
if (-not (Test-Path -LiteralPath $Launcher -PathType Leaf)) { throw 'SmartStock.exe is missing.' }

$trusted = @('S-1-5-18', 'S-1-5-32-544', 'S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464')
$writes = [Security.AccessControl.FileSystemRights]::Write -bor
    [Security.AccessControl.FileSystemRights]::Delete -bor
    [Security.AccessControl.FileSystemRights]::DeleteSubdirectoriesAndFiles -bor
    [Security.AccessControl.FileSystemRights]::ChangePermissions -bor
    [Security.AccessControl.FileSystemRights]::TakeOwnership

function Assert-ProtectedInstallationItem($item) {
    if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Unsafe SmartStock installation path.' }
    $acl = Get-Acl -LiteralPath $item.FullName
    if ($acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -notin $trusted) {
        throw 'SmartStock must be owned by Windows or Administrators.'
    }
    foreach ($rule in $acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])) {
        if ($rule.PropagationFlags -band [Security.AccessControl.PropagationFlags]::InheritOnly) { continue }
        if ($rule.AccessControlType -eq 'Allow' -and ($rule.FileSystemRights -band $writes) -and
            $rule.IdentityReference.Value -notin $trusted) { throw 'SmartStock is writable by an untrusted user.' }
    }
}

$folder = Get-Item -LiteralPath $AppDirectory
while ($folder) {
    Assert-ProtectedInstallationItem $folder
    if ($folder.FullName -eq $programFiles) { break }
    $folder = $folder.Parent
}
Get-ChildItem -LiteralPath $AppDirectory -Recurse -Force | ForEach-Object { Assert-ProtectedInstallationItem $_ }

$action = New-ScheduledTaskAction -Execute $Launcher -Argument $LaunchArgument -WorkingDirectory $AppDirectory
$now = Get-Date
$dailyStart = $now.Date.AddHours(7)
if ($dailyStart -le $now) { $dailyStart = $dailyStart.AddDays(1) }
$triggers = @((New-ScheduledTaskTrigger -AtLogOn), (New-ScheduledTaskTrigger -Daily -At $dailyStart))
$principal = New-ScheduledTaskPrincipal -GroupId 'S-1-5-4' -RunLevel Limited
$settings = New-ScheduledTaskSettingsSet -MultipleInstances IgnoreNew -ExecutionTimeLimit ([TimeSpan]::Zero) `
    -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
Register-ScheduledTask -TaskName $TaskName -TaskPath '\' -Action $action -Trigger $triggers `
    -Principal $principal -Settings $settings -Force | Out-Null
