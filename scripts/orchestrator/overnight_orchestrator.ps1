<#
.SYNOPSIS
    Autonomous single-writer overnight orchestrator for Friday Assistant.
    Uses Codex CLI as primary agent, hands off to Google Antigravity CLI on quota/usage limits,
    and waits safely for limit reset when both CLIs are exhausted.

.EXAMPLE
    .\scripts\orchestrator\overnight_orchestrator.ps1 -MaxIterations 20
    .\scripts\orchestrator\overnight_orchestrator.ps1 -DryRun -MaxIterations 2
#>
[CmdletBinding()]
param(
    [string]$RepoRoot = "",
    [int]$MaxIterations = 0,               # 0 = run until all tasks complete or genuinely blocked
    [int]$MaxRetriesPerTask = 3,           # Bounded non-quota retries per task
    [int]$CooldownFallbackMinutes = 15,    # Cooldown if both agents limited & reset time unknown
    [int]$AgentTimeoutSeconds = 1800,      # 30m per bounded task turn
    [ValidateSet("codex", "antigravity")]
    [string]$PreferredAgent = "codex",
    [string]$CodexPath = "",
    [string]$AgyPath = "",
    [switch]$DryRun,
    [switch]$CommitCheckpoints
)

$ErrorActionPreference = "Stop"
if (-not $RepoRoot) {
    $RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
}
. (Join-Path $PSScriptRoot "OrchestratorHelpers.ps1")

$runtimeDir = Join-Path $RepoRoot ".orchestrator"
$logsDir = Join-Path $runtimeDir "logs"
$lockPath = Join-Path $runtimeDir "repo.lock"
$statePath = Join-Path $runtimeDir "state.json"
$trackerPath = Join-Path $RepoRoot "TASK_TRACKER.md"

New-Item -ItemType Directory -Path $logsDir -Force | Out-Null

function Write-OrchLog {
    param([string]$Level, [string]$Msg)
    $stamp = (Get-Date).ToString("yyyy-MM-dd HH:mm:ss")
    $line = "[$stamp] [$Level] $Msg"
    Write-Output $line
    Add-Content -LiteralPath (Join-Path $runtimeDir "orchestrator.log") -Value $line -Encoding UTF8
}

function Save-OrchState {
    param([hashtable]$State)
    $State.updatedAt = (Get-Date).ToString("o")
    $State | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $statePath -Encoding UTF8
}

function Invoke-ProcessWithTimeout {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [Parameter(Mandatory = $true)][string[]]$Arguments,
        [Parameter(Mandatory = $true)][string]$WorkingDirectory,
        [string]$StdinText = "",
        [int]$TimeoutSec = 1800,
        [Parameter(Mandatory = $true)][string]$StdoutPath,
        [Parameter(Mandatory = $true)][string]$StderrPath
    )
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $FilePath
    # Quote args safely for Windows command line
    $quotedArgs = $Arguments | ForEach-Object {
        if ($_ -match '[\s"]') { '"' + ($_ -replace '"', '\"') + '"' } else { $_ }
    }
    $psi.Arguments = ($quotedArgs -join ' ')
    $psi.WorkingDirectory = $WorkingDirectory
    $psi.UseShellExecute = $false
    $psi.RedirectStandardInput = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.CreateNoWindow = $true
    $psi.EnvironmentVariables["JAVA_HOME"] = "C:\Program Files\Android\Android Studio\jbr"

    $proc = New-Object System.Diagnostics.Process
    $proc.StartInfo = $psi
    $null = $proc.Start()

    if ($StdinText) {
        $proc.StandardInput.Write($StdinText)
    }
    $proc.StandardInput.Close()

    $stdoutTask = $proc.StandardOutput.ReadToEndAsync()
    $stderrTask = $proc.StandardError.ReadToEndAsync()

    $timedOut = -not $proc.WaitForExit($TimeoutSec * 1000)
    if ($timedOut) {
        try { & taskkill /PID $proc.Id /T /F 2>$null | Out-Null } catch {}
        try { $proc.Kill() } catch {}
    }

    $stdoutText = $stdoutTask.GetAwaiter().GetResult()
    $stderrText = $stderrTask.GetAwaiter().GetResult()
    Set-Content -LiteralPath $StdoutPath -Value $stdoutText -Encoding UTF8
    Set-Content -LiteralPath $StderrPath -Value $stderrText -Encoding UTF8

    return [pscustomobject]@{
        exitCode = if ($timedOut) { 124 } else { $proc.ExitCode }
        timedOut = $timedOut
        stdout   = $stdoutText
        stderr   = $stderrText
        combined = "$stdoutText`n$stderrText"
    }
}

$codexExe = Resolve-CodexExecutable -ExplicitPath $CodexPath
$agyExe = Resolve-AgyExecutable -ExplicitPath $AgyPath

if (-not $DryRun) {
    if (-not $codexExe) { Write-OrchLog "WARN" "Codex CLI not found; Antigravity fallback only." }
    if (-not $agyExe) { Write-OrchLog "WARN" "Antigravity CLI (agy.exe) not found." }
    if (-not $codexExe -and -not $agyExe) { throw "Neither codex.exe nor agy.exe could be located." }
}

Acquire-RepoLock -LockPath $lockPath -Owner "overnight_orchestrator" | Out-Null
Write-OrchLog "INFO" "Acquired single-writer repository lock ($lockPath) PID=$PID"

try {
    $state = @{
        activeAgent          = $PreferredAgent
        codexLimitedUntil    = $null
        agyLimitedUntil      = $null
        taskRetries          = @{}
        iterations           = 0
        handoffs             = 0
        lastHandoffReason    = ""
        status               = "RUNNING"
    }
    if (Test-Path -LiteralPath $statePath) {
        try {
            $loaded = Get-Content -LiteralPath $statePath -Raw | ConvertFrom-Json
            if ($loaded.taskRetries) {
                foreach ($p in $loaded.taskRetries.PSObject.Properties) {
                    $state.taskRetries[$p.Name] = [int]$p.Value
                }
            }
            if ($loaded.handoffs) { $state.handoffs = [int]$loaded.handoffs }
        } catch {}
    }

    $iter = 0
    while ($true) {
        $iter++
        if ($MaxIterations -gt 0 -and $iter -gt $MaxIterations) {
            Write-OrchLog "INFO" "Reached MaxIterations=$MaxIterations. Exiting cleanly."
            $state.status = "MAX_ITERATIONS_REACHED"
            Save-OrchState $state
            break
        }

        $nextTask = Get-NextPendingTask -TrackerPath $trackerPath
        $stats = Get-TrackerStats -TrackerPath $trackerPath
        if (-not $nextTask) {
            Write-OrchLog "INFO" "No pending tasks remain in TASK_TRACKER.md (Done=$($stats.done)/$($stats.total), Blocked=$($stats.blocked))."
            $state.status = "COMPLETED_OR_BLOCKED"
            Save-OrchState $state
            break
        }

        $taskId = $nextTask.id
        $retries = if ($state.taskRetries.ContainsKey($taskId)) { $state.taskRetries[$taskId] } else { 0 }
        if ($retries -ge $MaxRetriesPerTask) {
            Write-OrchLog "WARN" "Task $taskId exceeded MaxRetriesPerTask=$MaxRetriesPerTask. Marking BLOCKED and advancing."
            Mark-TaskBlockedInTracker -TrackerPath $trackerPath -TaskId $taskId -Reason "Exceeded $MaxRetriesPerTask orchestrator retries; check .orchestrator/logs" | Out-Null
            continue
        }

        $now = Get-Date
        $codexReady = ($codexExe -ne $null) -and ((-not $state.codexLimitedUntil) -or ($now -ge [datetime]$state.codexLimitedUntil))
        $agyReady = ($agyExe -ne $null) -and ((-not $state.agyLimitedUntil) -or ($now -ge [datetime]$state.agyLimitedUntil))

        if (-not $DryRun) {
            # Also check live Antigravity quota before selecting it
            if ($agyReady -and (-not $codexReady -or $state.activeAgent -eq "antigravity")) {
                $usageText = (& $agyExe usage 2>&1 | Out-String)
                $parsedUsage = Parse-AgyUsageOutput -UsageText $usageText
                if ($parsedUsage.isExhausted) {
                    $agyReady = $false
                    $state.agyLimitedUntil = if ($parsedUsage.earliestResetAt) {
                        $parsedUsage.earliestResetAt.AddMinutes(1).ToString("o")
                    } else {
                        $now.AddMinutes($CooldownFallbackMinutes).ToString("o")
                    }
                    Write-OrchLog "WARN" "Antigravity CLI quota exhausted (5h=$($parsedUsage.fiveHourPct)%, weekly=$($parsedUsage.weeklyPct)%). Reset=$($state.agyLimitedUntil)"
                }
            }
        }

        $selectedAgent = $null
        if ($codexReady -and ($PreferredAgent -eq "codex" -or -not $agyReady)) {
            $selectedAgent = "codex"
        } elseif ($agyReady) {
            $selectedAgent = "antigravity"
        } elseif ($codexReady) {
            $selectedAgent = "codex"
        }

        if (-not $selectedAgent) {
            $waitTargets = @()
            if ($state.codexLimitedUntil) { $waitTargets += [datetime]$state.codexLimitedUntil }
            if ($state.agyLimitedUntil) { $waitTargets += [datetime]$state.agyLimitedUntil }
            $wakeAt = if ($waitTargets.Count -gt 0) { ($waitTargets | Sort-Object | Select-Object -First 1) } else { $now.AddMinutes($CooldownFallbackMinutes) }
            $sleepSec = [math]::Max(60, [int](($wakeAt - $now).TotalSeconds + 15))
            Write-OrchLog "WARN" "Both Codex and Antigravity reached limits. Sleeping ${sleepSec}s until $($wakeAt.ToString('yyyy-MM-dd HH:mm:ss')) to resume..."
            $state.status = "WAITING_FOR_LIMIT_RESET"
            Save-OrchState $state
            if ($DryRun) { break }
            Start-Sleep -Seconds $sleepSec
            continue
        }

        if ($state.activeAgent -ne $selectedAgent) {
            $state.handoffs++
            Write-OrchLog "INFO" "Agent handoff: $($state.activeAgent) -> $selectedAgent (handoffs=$($state.handoffs))"
        }
        $state.activeAgent = $selectedAgent
        $state.iterations = $iter
        $state.status = "RUNNING_TASK_$taskId"
        Save-OrchState $state

        $gitStatus = (& git -C $RepoRoot status --short 2>&1 | Out-String).Trim()
        $prompt = Build-AgentPrompt -AgentName $selectedAgent -Task $nextTask -HandoffReason $state.lastHandoffReason -GitStatusText $gitStatus
        $promptFile = Join-Path $runtimeDir "current_prompt.md"
        Set-Content -LiteralPath $promptFile -Value $prompt -Encoding UTF8
        $agyPromptArg = "Read and execute all instructions in $promptFile strictly."
        $runStamp = (Get-Date).ToString("yyyyMMdd_HHmmss")
        $stdoutPath = Join-Path $logsDir "${runStamp}_${selectedAgent}_${taskId}.out.log"
        $stderrPath = Join-Path $logsDir "${runStamp}_${selectedAgent}_${taskId}.err.log"
        $lastMsgPath = Join-Path $logsDir "${runStamp}_${selectedAgent}_${taskId}.last.txt"

        Write-OrchLog "INFO" "Iteration $iter | Agent=$selectedAgent | Task=$taskId ($($stats.done)/$($stats.total) done, retry=$retries/$MaxRetriesPerTask)"

        if ($DryRun) {
            Set-Content -LiteralPath $stdoutPath -Value "DRY RUN prompt for $selectedAgent on $taskId" -Encoding UTF8
            Write-OrchLog "INFO" "[DryRun] Would invoke $selectedAgent on $taskId"
            $state.taskRetries[$taskId] = $retries + 1
            Save-OrchState $state
            continue
        }

        $res = if ($selectedAgent -eq "codex") {
            Invoke-ProcessWithTimeout `
                -FilePath $codexExe `
                -Arguments @("exec", "-s", "workspace-write", "--approve-for-me", "-C", $RepoRoot, "--json", "-o", $lastMsgPath, "-") `
                -WorkingDirectory $RepoRoot `
                -StdinText $prompt `
                -TimeoutSec $AgentTimeoutSeconds `
                -StdoutPath $stdoutPath `
                -StderrPath $stderrPath
        } else {
            Invoke-ProcessWithTimeout `
                -FilePath $agyExe `
                -Arguments @("-p", $agyPromptArg, "--mode", "accept-edits", "--sandbox", "--output-format", "json", "--print-timeout", "${AgentTimeoutSeconds}s") `
                -WorkingDirectory $RepoRoot `
                -StdinText "" `
                -TimeoutSec ($AgentTimeoutSeconds + 60) `
                -StdoutPath $stdoutPath `
                -StderrPath $stderrPath
        }

        $hitLimit = Test-IsUsageLimitOutput -Text $res.combined -ExitCode $res.exitCode
        if ($hitLimit) {
            Write-OrchLog "WARN" "$selectedAgent hit usage/rate limit (exit=$($res.exitCode)). Preserving unfinished workspace edits and handing off."
            if ($selectedAgent -eq "codex") {
                $state.codexLimitedUntil = (Get-Date).AddMinutes($CooldownFallbackMinutes).ToString("o")
            } else {
                $usageText = (& $agyExe usage 2>&1 | Out-String)
                $parsed = Parse-AgyUsageOutput -UsageText $usageText
                $state.agyLimitedUntil = if ($parsed.earliestResetAt) {
                    $parsed.earliestResetAt.AddMinutes(1).ToString("o")
                } else {
                    (Get-Date).AddMinutes($CooldownFallbackMinutes).ToString("o")
                }
            }
            $state.lastHandoffReason = "$selectedAgent hit usage/rate limit during $taskId"
            Save-OrchState $state
            # Do NOT increment taskRetries for quota exhaustion; hand off immediately
            continue
        }

        $state.lastHandoffReason = ""
        $afterTask = Get-NextPendingTask -TrackerPath $trackerPath
        $taskAdvanced = (-not $afterTask) -or ($afterTask.id -ne $taskId)

        if ($res.exitCode -eq 0 -and $taskAdvanced) {
            Write-OrchLog "INFO" "Task $taskId verified DONE by $selectedAgent."
            $state.taskRetries.Remove($taskId) | Out-Null
            if ($CommitCheckpoints) {
                $committed = Save-LocalGitCheckpoint -RepoRoot $RepoRoot -Message "Checkpoint($selectedAgent): complete $taskId"
                if ($committed) {
                    Write-OrchLog "INFO" "Created local Git checkpoint commit for $taskId."
                }
            }
        } elseif ($res.exitCode -eq 0) {
            Write-OrchLog "WARN" "$selectedAgent exited 0 but $taskId is still unchecked in TASK_TRACKER.md (retry $($retries + 1)/$MaxRetriesPerTask)."
            $state.taskRetries[$taskId] = $retries + 1
        } else {
            Write-OrchLog "ERROR" "$selectedAgent failed on $taskId (exit=$($res.exitCode), timedOut=$($res.timedOut)). Log=$stdoutPath"
            $state.taskRetries[$taskId] = $retries + 1
        }
        Save-OrchState $state
    }
} finally {
    Release-RepoLock -LockPath $lockPath -CurrentPid $PID
    Write-OrchLog "INFO" "Released repository lock."
}
