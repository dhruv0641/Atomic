# Verification test suite for Overnight Orchestrator (lock, quota detection, handoff, tracker, dry-run)
[CmdletBinding()]
param(
    [switch]$IncludeLiveCliProbe
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "OrchestratorHelpers.ps1")

function Assert-True {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw "ASSERTION FAILED: $Message" }
}

$tempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("friday_orch_test_" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Path $tempDir -Force | Out-Null

try {
    Write-Output "1. Testing executable discovery..."
    $codex = Resolve-CodexExecutable
    $agy = Resolve-AgyExecutable
    Assert-True ($null -ne $codex) "Codex executable must be discovered"
    Assert-True ($null -ne $agy) "Antigravity executable (agy.exe) must be discovered"
    Write-Output "   PASS: codex=$codex | agy=$agy"

    Write-Output "2. Testing single-writer lock & stale-lock recovery..."
    $lockFile = Join-Path $tempDir "repo.lock"
    Assert-True (Acquire-RepoLock -LockPath $lockFile -Owner "test1" -CurrentPid $PID) "Initial lock acquire"
    $blockedOtherPid = $false
    try {
        # Use active parent/different PID (or powershell own PID won't block same PID, so spawn sleeping child PID)
        $child = Start-Process -FilePath "powershell.exe" -ArgumentList "-NoProfile -Command Start-Sleep -Seconds 5" -PassThru -WindowStyle Hidden
        try {
            Set-Content -LiteralPath $lockFile -Value (@{ pid = $child.Id; owner = "child"; acquiredAt = (Get-Date).ToString("o") } | ConvertTo-Json) -Encoding UTF8
            try {
                Acquire-RepoLock -LockPath $lockFile -Owner "contender" -CurrentPid $PID | Out-Null
            } catch {
                $blockedOtherPid = $true
            }
        } finally {
            Stop-Process -Id $child.Id -Force -ErrorAction SilentlyContinue
        }
    } catch {}
    Assert-True $blockedOtherPid "Concurrent active PID must be rejected by Acquire-RepoLock"

    # Write dead PID lock and confirm stale recovery succeeds
    Set-Content -LiteralPath $lockFile -Value (@{ pid = 999999; owner = "dead"; acquiredAt = (Get-Date).ToString("o") } | ConvertTo-Json) -Encoding UTF8
    Assert-True (Acquire-RepoLock -LockPath $lockFile -Owner "recovery" -CurrentPid $PID) "Stale dead-PID lock must be reclaimed"
    Release-RepoLock -LockPath $lockFile -CurrentPid $PID
    Assert-True (-not (Test-Path -LiteralPath $lockFile)) "Lockfile must be removed on release"
    Write-Output "   PASS: Single-writer lock + stale recovery verified"

    Write-Output "3. Testing quota / rate-limit detection & agy usage parsing..."
    Assert-True (Test-IsUsageLimitOutput -Text "Error: 429 Too Many Requests - usage limit exceeded" -ExitCode 1) "429 detection"
    Assert-True (Test-IsUsageLimitOutput -Text "You've hit your limit · resets 6am" -ExitCode 1) "Codex hit-limit detection"
    Assert-True (-not (Test-IsUsageLimitOutput -Text "Compilation error in CallContactTool.kt" -ExitCode 1)) "Non-quota compile error must not trigger handoff"

    $sampleUsage = @"
Gemini Models  Weekly Limit Remaining     0%   2026-12-22 18:25 IST
Gemini Models  Five Hour Limit Remaining  0%   2026-12-18 06:27 IST
"@
    $parsed = Parse-AgyUsageOutput -UsageText $sampleUsage
    Assert-True $parsed.isExhausted "0% remaining must mark exhausted"
    Assert-True ($parsed.fiveHourPct -eq 0 -and $parsed.weeklyPct -eq 0) "Percentages parsed"
    Assert-True ($null -ne $parsed.earliestResetAt) "Earliest reset timestamp parsed"
    Write-Output "   PASS: Usage limit classifiers & agy reset parser verified"

    Write-Output "4. Testing TASK_TRACKER.md parsing & blocked marking..."
    $sampleTracker = Join-Path $tempDir "TASK_TRACKER.md"
    Set-Content -LiteralPath $sampleTracker -Value @(
        "## Phase 1"
        "- [x] **P1-1:** Already done (DONE)"
        "- [ ] **P1-2:** Fix mic ownership (TODO)"
        "- [ ] **P1-3:** Improve speech gain (TODO)"
    ) -Encoding UTF8
    $next = Get-NextPendingTask -TrackerPath $sampleTracker
    Assert-True ($next.id -eq "P1-2") "Next pending task must be P1-2, got $($next.id)"
    $stats = Get-TrackerStats -TrackerPath $sampleTracker
    Assert-True ($stats.done -eq 1 -and $stats.todo -eq 2 -and $stats.total -eq 3) "Stats count mismatch"
    Assert-True (Mark-TaskBlockedInTracker -TrackerPath $sampleTracker -TaskId "P1-2" -Reason "Test block") "Mark blocked"
    $next2 = Get-NextPendingTask -TrackerPath $sampleTracker
    Assert-True ($next2.id -eq "P1-3") "After P1-2 blocked, next pending must be P1-3, got $($next2.id)"
    Write-Output "   PASS: Tracker parser & blocked escalation verified"

    Write-Output "5. Testing end-to-end mock Codex -> Antigravity handoff preserving unfinished work..."
    $mockRepo = Join-Path $tempDir "mock_repo"
    New-Item -ItemType Directory -Path $mockRepo -Force | Out-Null
    & git -C $mockRepo init | Out-Null
    & git -C $mockRepo config user.email "test@example.com" | Out-Null
    & git -C $mockRepo config user.name "Test" | Out-Null
    Set-Content -LiteralPath (Join-Path $mockRepo "TASK_TRACKER.md") -Value @(
        "## Mock Phase"
        "- [ ] **MOCK-1:** Mock handoff task (TODO)"
    ) -Encoding UTF8
    & git -C $mockRepo add TASK_TRACKER.md | Out-Null
    & git -C $mockRepo commit -m "init" | Out-Null

    # Create mock codex.cmd (writes unfinished file + hits usage limit) and mock agy.cmd (handles 'usage' or verifies unfinished file + marks DONE)
    $mockCodex = Join-Path $tempDir "mock_codex.cmd"
    $mockAgy = Join-Path $tempDir "mock_agy.cmd"

    Set-Content -LiteralPath $mockCodex -Value @"
@echo off
echo partial-edit-from-codex > "$mockRepo\unfinished.txt"
echo ERROR: You have reached your usage limit. Try again later. 1>&2
exit /b 1
"@ -Encoding ASCII

    Set-Content -LiteralPath $mockAgy -Value @"
@echo off
if "%~1"=="usage" (
    echo Gemini Models  Weekly Limit Remaining     75%%   2026-12-22 18:25 IST
    echo Gemini Models  Five Hour Limit Remaining  100%%  2026-12-18 06:27 IST
    exit /b 0
)
if not exist "$mockRepo\unfinished.txt" (
    echo Codex unfinished work was lost! 1>&2
    exit /b 2
)
(
echo ## Mock Phase
echo - [x] **MOCK-1:** Mock handoff task ^(DONE^)
) > "$mockRepo\TASK_TRACKER.md"
echo {"status":"ok","agent":"antigravity"}
exit /b 0
"@ -Encoding ASCII

    $orchScript = Join-Path $PSScriptRoot "overnight_orchestrator.ps1"
    $out = & powershell -NoProfile -ExecutionPolicy Bypass -File $orchScript `
        -RepoRoot $mockRepo -MaxIterations 5 -CodexPath $mockCodex -AgyPath $mockAgy -CommitCheckpoints 2>&1 | Out-String
    $orchState = Get-Content -LiteralPath (Join-Path $mockRepo ".orchestrator\state.json") -Raw | ConvertFrom-Json
    Assert-True ($orchState.handoffs -ge 1) "Expected Codex->Antigravity handoff count >= 1, output:`n$out"
    Assert-True ($orchState.status -eq "COMPLETED_OR_BLOCKED") "Expected COMPLETED_OR_BLOCKED, got $($orchState.status)`n$out"
    Assert-True (Test-Path -LiteralPath (Join-Path $mockRepo "unfinished.txt")) "Unfinished file must be preserved"
    $gitLog = (& git -C $mockRepo log --oneline -n 3 | Out-String)
    Assert-True ($gitLog -match "Checkpoint\(antigravity\): complete MOCK-1") "Expected local Git checkpoint commit, got:`n$gitLog"
    Write-Output "   PASS: End-to-end Codex -> Antigravity handoff + unfinished-work preservation + checkpoint verified"

    if ($IncludeLiveCliProbe) {
        Write-Output "6. Running harmless live CLI smoke probe (read-only)..."
        $agyLive = (& $agy usage 2>&1 | Out-String)
        Assert-True ($agyLive -match "Limit Remaining") "agy usage probe failed: $agyLive"
        $codexVer = (& $codex --version 2>&1 | Out-String)
        Assert-True ($codexVer -match "codex") "codex --version failed: $codexVer"
        Write-Output "   PASS: Live Codex ($($codexVer.Trim())) and Antigravity usage probe verified"
    }

    Write-Output "ALL ORCHESTRATOR TESTS PASSED"
} finally {
    Remove-Item -LiteralPath $tempDir -Recurse -Force -ErrorAction SilentlyContinue
}
