# Registers a daily Windows Task Scheduler job that runs pull-backup.ps1 (Windows PowerShell 5.1 - ASCII only).
# -StartWhenAvailable: if the PC is off at the planned time, the task runs as soon as it is back on.
# Runs as the current user, only while logged on - no stored password.
#
#   powershell -NoProfile -ExecutionPolicy Bypass -File register-pull-task.ps1            (default 20:00)
#   powershell -NoProfile -ExecutionPolicy Bypass -File register-pull-task.ps1 -At 21:30
param([string]$At = '20:00')
$ErrorActionPreference = 'Stop'

$script = Join-Path $PSScriptRoot 'pull-backup.ps1'
if (-not (Test-Path $script)) { throw "pull-backup.ps1 not found next to this file: $script" }

$action = New-ScheduledTaskAction -Execute 'powershell.exe' `
    -Argument ('-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "{0}"' -f $script)
$trigger = New-ScheduledTaskTrigger -Daily -At $At
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -RunOnlyIfNetworkAvailable `
    -ExecutionTimeLimit (New-TimeSpan -Minutes 30)

Register-ScheduledTask -TaskName 'HustlyTasker DB backup pull' -Action $action -Trigger $trigger -Settings $settings `
    -Description 'Copies the nightly encrypted HustlyTasker DB backups from Cloudflare R2 to this PC.' -Force | Out-Null

Get-ScheduledTask -TaskName 'HustlyTasker DB backup pull' | Select-Object TaskName, State
'Registered. Test now with:  Start-ScheduledTask -TaskName "HustlyTasker DB backup pull"'
