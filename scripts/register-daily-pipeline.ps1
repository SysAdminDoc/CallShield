<#
.SYNOPSIS
    Registers the daily data run (run_daily_pipeline.py) with Windows Task Scheduler.

.DESCRIPTION
    Adds a task for the signed-in user that runs scripts/run_daily_pipeline.py
    once a day from this repository and appends everything it prints to a log
    file outside the repository. It needs no elevation.

    No key is written into the task. The run finds the feed signing key, the
    report seal key and FTC_API_KEY where it always does: in the user's
    environment variables and in ~/.callshield.

    The task runs only while you're signed in (a locked screen is fine), because
    the push uses the Git sign-in saved in your Windows session. If the PC was
    off or asleep at the set time, it runs once the PC is back.

    Running this again replaces the task, so use it to change the time as well.

.PARAMETER At
    The local time of day to run, 06:00 unless given.

.PARAMETER Python
    The Python to run it with. Left out, the first one on PATH that has the
    pipeline's packages (scripts/requirements.txt) is used.

.PARAMETER LogFile
    Where the runs are logged. %LOCALAPPDATA%\CallShield\daily-pipeline.log
    unless given.

.PARAMETER Unregister
    Removes the task. The log file stays.

.EXAMPLE
    powershell -File scripts/register-daily-pipeline.ps1 -WhatIf

.EXAMPLE
    powershell -File scripts/register-daily-pipeline.ps1 -At 05:30

.EXAMPLE
    powershell -File scripts/register-daily-pipeline.ps1 -Unregister
#>

[CmdletBinding(SupportsShouldProcess = $true)]
param(
    [ValidatePattern('^([01]?\d|2[0-3]):[0-5]\d$')]
    [string]$At = '06:00',
    [string]$Python,
    [string]$LogFile = (Join-Path $env:LOCALAPPDATA 'CallShield\daily-pipeline.log'),
    [switch]$Unregister
)

$ErrorActionPreference = 'Stop'
$taskName = 'CallShield daily data run'
$repoRoot = Split-Path -Parent $PSScriptRoot
$command = Join-Path $PSScriptRoot 'run_daily_pipeline.py'

if ($Unregister) {
    if (-not (Get-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue)) {
        Write-Host "There is no task named '$taskName'."
        return
    }
    if ($PSCmdlet.ShouldProcess($taskName, 'Remove the scheduled task')) {
        Unregister-ScheduledTask -TaskName $taskName -Confirm:$false
        Write-Host "Removed '$taskName'."
    }
    return
}

# The interpreter's own path when it can import what the pipeline needs, else nothing.
# Windows PowerShell turns a program's stderr into an error record, so errors can't stop here.
function Get-PipelinePython {
    param([string]$Candidate)
    $ErrorActionPreference = 'Continue'
    $probe = 'import sys, requests, publicsuffixlist, cryptography, phonenumbers; print(sys.executable)'
    $found = & $Candidate -c $probe 2>$null
    if ($LASTEXITCODE -eq 0) { return $found }
}

$candidates = if ($Python) {
    @($Python)
} else {
    # The WindowsApps entries are Store shortcuts, not a Python. The braces around
    # $_.Source matter: `ForEach-Object Source` does nothing under -WhatIf.
    @(Get-Command python3, python -All -CommandType Application -ErrorAction SilentlyContinue |
        Where-Object { $_.Source -notmatch '\\Microsoft\\WindowsApps\\' } |
        ForEach-Object { $_.Source } | Select-Object -Unique)
}
$interpreter = $candidates | ForEach-Object { Get-PipelinePython $_ } | Select-Object -First 1
if (-not $interpreter) {
    throw ("No Python with the pipeline's packages was found{0}. Run 'pip install -r scripts/requirements.txt', or name one with -Python." -f
        $(if ($candidates) { ' (tried ' + ($candidates -join ', ') + ')' }))
}
# pythonw.exe is the same Python without a console window, which would otherwise
# sit on the desktop for the whole run and end the run when closed.
$windowless = Join-Path (Split-Path -Parent $interpreter) 'pythonw.exe'
if (Test-Path -LiteralPath $windowless) { $interpreter = $windowless }

$logPath = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($LogFile)
if ($logPath.StartsWith($repoRoot + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
    throw "The log file has to sit outside the repository: $logPath"
}

$startTime = [datetime]::ParseExact($At, 'H:mm', [cultureinfo]::InvariantCulture)
$task = @{
    Action    = New-ScheduledTaskAction -Execute $interpreter -Argument "`"$command`" --log `"$logPath`"" -WorkingDirectory $repoRoot
    Trigger   = New-ScheduledTaskTrigger -Daily -At $startTime
    Principal = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" -LogonType Interactive -RunLevel Limited
    # The command calls a lock older than 12 hours stale, so a run ends by then.
    Settings  = New-ScheduledTaskSettingsSet -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
        -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Hours 12)
}

Write-Host "Task:    $taskName, daily at $($startTime.ToString('HH:mm')) as $($task.Principal.UserId)"
Write-Host "Runs:    $($task.Action.Execute) $($task.Action.Arguments)"
Write-Host "In:      $repoRoot"
Write-Host "Logs to: $logPath"

if ($PSCmdlet.ShouldProcess($taskName, 'Register the scheduled task')) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $logPath) | Out-Null
    $description = 'Imports, merges, signs and publishes the CallShield data feeds. See data/README.md.'
    Register-ScheduledTask -TaskName $taskName -Description $description -Force @task | Out-Null
    Write-Host 'Registered. To try it now, run:'
    Write-Host "  Start-ScheduledTask -TaskName '$taskName'"
}
