# Pull the nightly encrypted DB backups from Cloudflare R2 to this Windows PC (second copy, runbook
# deploy/PREPARATION_RUNBOOK.md section 4). Windows PowerShell 5.1 - keep this file ASCII only.
#
# The files stay encrypted (*.dump.age): this script never needs the age private key.
# Needs rclone (winget install Rclone.Rclone) and a remote made with `rclone config` using a READ-ONLY R2 token
# scoped to the backup bucket (default remote name below: hustly-backup-ro).
#
# Run by hand:   powershell -NoProfile -ExecutionPolicy Bypass -File pull-backup.ps1
# Scheduled:     register-pull-task.ps1 (daily, and catches up when the PC was off at the planned time).
param(
    [string]$Remote = 'hustly-backup-ro:hustly-db-backups/daily',
    [string]$Dest = (Join-Path $env:USERPROFILE 'Backups\HustlyTasker'),
    [int]$Keep = 30,
    [string]$Rclone = 'rclone'
)
$ErrorActionPreference = 'Stop'

New-Item -ItemType Directory -Force -Path $Dest | Out-Null
$log = Join-Path $Dest 'pull-backup.log'

function Write-Log([string]$msg) {
    Add-Content -Path $log -Value ('{0}  {1}' -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'), $msg)
}

try {
    # Only the last 14 days are fetched; files already here (same name and size) are skipped.
    & $Rclone copy $Remote $Dest --include '*.dump.age' --max-age 14d --log-file $log --log-level NOTICE
    if ($LASTEXITCODE -ne 0) { throw "rclone exited with $LASTEXITCODE" }

    # File names carry a UTC timestamp (hustlytasker-YYYYMMDD-HHMM.dump.age): newest first by name.
    $files = Get-ChildItem -Path $Dest -Filter '*.dump.age' | Sort-Object Name -Descending
    $files | Select-Object -Skip $Keep | Remove-Item -Force

    $newest = $files | Select-Object -First 1
    if ($null -eq $newest) { throw 'no backup file found after the copy' }
    $ageHours = ((Get-Date).ToUniversalTime() - $newest.LastWriteTimeUtc).TotalHours
    Write-Log ('ok - newest {0} ({1:N0} KB), {2} kept' -f $newest.Name, ($newest.Length / 1KB), [Math]::Min($files.Count, $Keep))
    if ($ageHours -gt 36) {
        Write-Log ('WARNING - newest backup is {0:N0} hours old: check the VPS backup job / Healthchecks.io' -f $ageHours)
    }
}
catch {
    Write-Log ('FAILED - {0}' -f $_.Exception.Message)
    exit 1
}
