param(
  [Parameter(Mandatory = $true)][string]$Pythonw,
  [Parameter(Mandatory = $true)][string]$Config
)
$ErrorActionPreference = 'Stop'
$pythonPath = (Resolve-Path -LiteralPath $Pythonw).Path
$configPath = (Resolve-Path -LiteralPath $Config).Path
$scriptPath = Join-Path $PSScriptRoot 'production-backups.py'
if ([IO.Path]::GetFileName($pythonPath) -ne 'pythonw.exe' -or !(Test-Path -LiteralPath $scriptPath -PathType Leaf)) {
  throw 'An existing pythonw.exe and the verified backup utility are required.'
}
$taskName = 'AegisTriageEncryptedBackupPull'
if (Get-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue) {
  throw 'The dedicated task already exists; inspect it before replacing it.'
}
$arguments = '"{0}" pull --config "{1}"' -f $scriptPath, $configPath
$action = New-ScheduledTaskAction -Execute $pythonPath -Argument $arguments
$hourly = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) -RepetitionInterval (New-TimeSpan -Hours 1)
$logon = New-ScheduledTaskTrigger -AtLogOn -User ([Security.Principal.WindowsIdentity]::GetCurrent().Name)
$principal = New-ScheduledTaskPrincipal -UserId ([Security.Principal.WindowsIdentity]::GetCurrent().Name) -LogonType Interactive -RunLevel Limited
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Minutes 10) -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
Register-ScheduledTask -TaskName $taskName -Action $action -Trigger @($hourly, $logon) -Principal $principal -Settings $settings | Out-Null
Write-Output 'Registered the dedicated hourly/logon encrypted backup pull task.'
