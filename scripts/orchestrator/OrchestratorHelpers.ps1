# Helper functions for the Friday Assistant autonomous overnight orchestrator.
# Designed for PowerShell 5.1+ compatibility on Windows.

Set-StrictMode -Version Latest

function Resolve-CodexExecutable {
    param([string]$ExplicitPath = "")
    if ($ExplicitPath -and (Test-Path -LiteralPath $ExplicitPath)) {
        return $ExplicitPath
    }
    $cmd = Get-Command codex.exe -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }

    $appx = Get-AppxPackage -Name "OpenAI.Codex" -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($appx -and $appx.InstallLocation) {
        $candidate = Join-Path $appx.InstallLocation "app\resources\codex.exe"
        if (Test-Path -LiteralPath $candidate) { return $candidate }
    }

    $glob = Get-ChildItem -Path "C:\Program Files\WindowsApps\OpenAI.Codex*\app\resources\codex.exe" -ErrorAction SilentlyContinue |
        Sort-Object FullName -Descending | Select-Object -First 1
    if ($glob) { return $glob.FullName }
    return $null
}

function Resolve-AgyExecutable {
    param([string]$ExplicitPath = "")
    if ($ExplicitPath -and (Test-Path -LiteralPath $ExplicitPath)) {
        return $ExplicitPath
    }
    $cmd = Get-Command agy.exe -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }

    $fallback = Join-Path $env:USERPROFILE ".gemini\bin\agy.exe"
    if (Test-Path -LiteralPath $fallback) { return $fallback }
    return $null
}

function Acquire-RepoLock {
    param(
        [Parameter(Mandatory = $true)][string]$LockPath,
        [string]$Owner = "orchestrator",
        [int]$CurrentPid = $PID
    )
    $parent = Split-Path -Parent $LockPath
    if ($parent -and -not (Test-Path -LiteralPath $parent)) {
        New-Item -ItemType Directory -Path $parent -Force | Out-Null
    }

    if (Test-Path -LiteralPath $LockPath) {
        $existing = $null
        try {
            $raw = Get-Content -LiteralPath $LockPath -Raw -ErrorAction Stop
            if ($raw) { $existing = $raw | ConvertFrom-Json }
        } catch {
            $existing = $null
        }

        if ($existing -and $existing.pid -and ([int]$existing.pid -ne $CurrentPid)) {
            $proc = Get-Process -Id ([int]$existing.pid) -ErrorAction SilentlyContinue
            if ($proc) {
                throw "Repository lock held by active PID $($existing.pid) (owner=$($existing.owner), started=$($existing.acquiredAt))"
            }
        }
        # Stale lock (dead PID or corrupt lockfile) — reclaim safely
        Remove-Item -LiteralPath $LockPath -Force -ErrorAction SilentlyContinue
    }

    $payload = [ordered]@{
        pid        = $CurrentPid
        owner      = $Owner
        host       = $env:COMPUTERNAME
        acquiredAt = (Get-Date).ToString("o")
    } | ConvertTo-Json -Depth 4

    # Atomic create using FileMode::CreateNew so concurrent processes cannot both succeed
    $fs = $null
    try {
        $fs = [System.IO.File]::Open($LockPath, [System.IO.FileMode]::CreateNew, [System.IO.FileAccess]::Write, [System.IO.FileShare]::None)
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($payload)
        $fs.Write($bytes, 0, $bytes.Length)
        $fs.Flush()
    } finally {
        if ($fs) { $fs.Dispose() }
    }
    return $true
}

function Release-RepoLock {
    param(
        [Parameter(Mandatory = $true)][string]$LockPath,
        [int]$CurrentPid = $PID
    )
    if (-not (Test-Path -LiteralPath $LockPath)) { return }
    try {
        $raw = Get-Content -LiteralPath $LockPath -Raw -ErrorAction Stop
        $existing = $raw | ConvertFrom-Json
        if (-not $existing.pid -or [int]$existing.pid -eq $CurrentPid) {
            Remove-Item -LiteralPath $LockPath -Force -ErrorAction SilentlyContinue
        }
    } catch {
        Remove-Item -LiteralPath $LockPath -Force -ErrorAction SilentlyContinue
    }
}

function Test-IsUsageLimitOutput {
    param(
        [string]$Text,
        [int]$ExitCode = 0
    )
    if (-not $Text) { return $false }
    $patterns = @(
        'usage[_\s-]*limit',
        'rate[_\s-]*limit',
        'quota\s*(exceeded|exhausted|limit|reached)',
        'insufficient[_\s-]*quota',
        'too many requests',
        '\b429\b',
        'hit your limit',
        'limit reached',
        'resets?\s+(at|in|on)\s+',
        'five hour limit remaining\s+0%',
        'weekly limit remaining\s+0%',
        'try again later'
    )
    foreach ($p in $patterns) {
        if ($Text -imatch $p) {
            return $true
        }
    }
    return $false
}

function Parse-AgyUsageOutput {
    param([string]$UsageText)
    $result = [ordered]@{
        isExhausted     = $false
        fiveHourPct     = $null
        weeklyPct       = $null
        earliestResetAt = $null
        raw             = $UsageText
    }
    if (-not $UsageText) { return [pscustomobject]$result }

    $resetCandidates = New-Object System.Collections.Generic.List[datetime]

    foreach ($line in ($UsageText -split "`r?`n")) {
        if ($line -match 'Five Hour Limit Remaining\s+(\d+)%(?:\s+(\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2})(?:\s+(\w+))?)?') {
            $pct = [int]$Matches[1]
            $result.fiveHourPct = $pct
            if ($pct -le 0) {
                $result.isExhausted = $true
                if ($Matches[2]) {
                    $dt = Parse-IstOrLocalTimestamp -DateText $Matches[2] -TzLabel $Matches[3]
                    if ($dt) { $resetCandidates.Add($dt) }
                }
            }
        }
        if ($line -match 'Weekly Limit Remaining\s+(\d+)%(?:\s+(\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2})(?:\s+(\w+))?)?') {
            $pct = [int]$Matches[1]
            $result.weeklyPct = $pct
            if ($pct -le 0) {
                $result.isExhausted = $true
                if ($Matches[2]) {
                    $dt = Parse-IstOrLocalTimestamp -DateText $Matches[2] -TzLabel $Matches[3]
                    if ($dt) { $resetCandidates.Add($dt) }
                }
            }
        }
    }

    if ($resetCandidates.Count -gt 0) {
        $result.earliestResetAt = ($resetCandidates | Sort-Object | Select-Object -First 1)
    }
    return [pscustomobject]$result
}

function Parse-IstOrLocalTimestamp {
    param(
        [string]$DateText,
        [string]$TzLabel
    )
    if (-not $DateText) { return $null }
    try {
        $parsed = [datetime]::ParseExact($DateText.Trim(), "yyyy-MM-dd HH:mm", [System.Globalization.CultureInfo]::InvariantCulture)
        if ($TzLabel -eq "IST") {
            $istOffset = [TimeSpan]::FromHours(5.5)
            $dto = New-Object System.DateTimeOffset($parsed, $istOffset)
            return $dto.LocalDateTime
        }
        return $parsed
    } catch {
        return $null
    }
}

function Get-NextPendingTask {
    param([Parameter(Mandatory = $true)][string]$TrackerPath)
    if (-not (Test-Path -LiteralPath $TrackerPath)) { return $null }
    $lines = Get-Content -LiteralPath $TrackerPath -Encoding UTF8
    $currentSection = ""
    foreach ($line in $lines) {
        if ($line -match '^##\s+(.+)$') {
            $currentSection = $Matches[1].Trim()
            continue
        }
        if ($line -match '^\s*-\s+\[\s\]\s+\*\*([A-Z0-9-]+):\*\*\s+(.+)$') {
            $taskId = $Matches[1].Trim()
            $desc = $Matches[2].Trim()
            return [pscustomobject]@{
                id          = $taskId
                section     = $currentSection
                description = $desc
            }
        }
    }
    return $null
}

function Get-TrackerStats {
    param([Parameter(Mandatory = $true)][string]$TrackerPath)
    if (-not (Test-Path -LiteralPath $TrackerPath)) {
        return [pscustomobject]@{ done = 0; todo = 0; blocked = 0; total = 0; percent = 0 }
    }
    $lines = Get-Content -LiteralPath $TrackerPath -Encoding UTF8
    $done = 0
    $todo = 0
    $blocked = 0
    foreach ($line in $lines) {
        if ($line -match '^\s*-\s+\[x\]\s+\*\*[A-Z0-9-]+:\*\*') { $done++ }
        elseif ($line -match '^\s*-\s+\[\s\]\s+\*\*[A-Z0-9-]+:\*\*') { $todo++ }
        elseif ($line -match '^\s*-\s+\[!\]\s+\*\*[A-Z0-9-]+:\*\*') { $blocked++ }
    }
    $total = $done + $todo + $blocked
    $pct = if ($total -gt 0) { [math]::Round(($done * 100.0) / $total, 1) } else { 0 }
    return [pscustomobject]@{
        done    = $done
        todo    = $todo
        blocked = $blocked
        total   = $total
        percent = $pct
    }
}

function Mark-TaskBlockedInTracker {
    param(
        [Parameter(Mandatory = $true)][string]$TrackerPath,
        [Parameter(Mandatory = $true)][string]$TaskId,
        [string]$Reason = "Exceeded bounded retry budget"
    )
    if (-not (Test-Path -LiteralPath $TrackerPath)) { return $false }
    $lines = Get-Content -LiteralPath $TrackerPath -Encoding UTF8
    $updated = $false
    $out = foreach ($line in $lines) {
        if (-not $updated -and $line -match "^(\s*-\s+)\[\s\](\s+\*\*$([regex]::Escape($TaskId)):\*\*\s+.*)$") {
            $updated = $true
            $prefix = $Matches[1]
            $rest = $Matches[2] -replace '\(`TODO`\)\s*$', ''
            "${prefix}[!]$rest (`BLOCKED`: $Reason)"
        } else {
            $line
        }
    }
    if ($updated) {
        Set-Content -LiteralPath $TrackerPath -Value $out -Encoding UTF8
    }
    return $updated
}

function Build-AgentPrompt {
    param(
        [Parameter(Mandatory = $true)][string]$AgentName,
        [Parameter(Mandatory = $true)]$Task,
        [string]$HandoffReason = "",
        [string]$GitStatusText = ""
    )
    $handoffNote = if ($HandoffReason) {
        "HANDOFF NOTICE: Previous agent yielded because: $HandoffReason. Inspect any unfinished workspace edits (`git status` / `git diff`) and continue cleanly without discarding work.`n"
    } else { "" }

    $gitSnippet = if ($GitStatusText) {
        "Current working tree status:`n$GitStatusText`n"
    } else { "" }

    return @"
You are running autonomously as **$AgentName** inside the Friday Assistant Android repository (`C:\Users\dobar_zdc9vhh\AndroidStudioProjects\Atom`) on branch `impl/master-transformation`.

${handoffNote}${gitSnippet}Current highest-priority incomplete task from `TASK_TRACKER.md`:
- **Task ID:** $($Task.id)
- **Phase:** $($Task.section)
- **Description:** $($Task.description)

Mandatory instructions:
1. Read `TASK_TRACKER.md`, `PROGRESS.md`, `IMPLEMENTATION_PLAN.md`, `TEST_REPORT.md`, and the relevant sections of `MASTER_IMPLEMENTATION.md` plus existing code before editing.
2. Execute the lifecycle strictly: Analyze -> Implement -> Build -> Test -> Verify -> Mark DONE -> Continue.
3. Focus on completing **$($Task.id)** (and tightly coupled sub-items in the same milestone if clean). Verify with real builds/tests (`JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'`, `.\gradlew.bat testDebugUnitTest lintDebug`, and `connectedDebugAndroidTest` / `am instrument` on connected OnePlus 12 if relevant).
4. NEVER run `adb uninstall`, `pm clear`, `git push`, `git reset --hard`, or expose/modify `keystore.properties` / `*.jks` / credentials. Always install debug builds in-place with `:app:installDebug`.
5. Update `TASK_TRACKER.md` (flip `[x]` + completion counts ONLY if verified; flip `[!]` `BLOCKED` if human intervention/hardware is genuinely required), update `PROGRESS.md`, `TEST_REPORT.md`, and `docs/engineering/*`.
6. Stop cleanly after finishing and verifying this task (leaving a clear summary in your final response). Do NOT push to remote.
"@
}

function Save-LocalGitCheckpoint {
    param(
        [Parameter(Mandatory = $true)][string]$RepoRoot,
        [Parameter(Mandatory = $true)][string]$Message
    )
    Push-Location $RepoRoot
    try {
        $dirty = & git status --porcelain --untracked-files=all 2>$null
        if (-not $dirty) { return $false }

        # Never stage keystores, credentials, local.properties, .idea, or .orchestrator
        & git add -A -- . ':!*.jks' ':!*.keystore' ':!keystore.properties' ':!secrets.properties' ':!local.properties' ':!.idea/' ':!.orchestrator/' 2>$null | Out-Null
        $staged = & git diff --cached --name-only 2>$null
        if (-not $staged) { return $false }

        & git commit -m $Message 2>$null | Out-Null
        return ($LASTEXITCODE -eq 0)
    } finally {
        Pop-Location
    }
}
