param(
    [Parameter(Position = 0)]
    [string]$Message = "",
    [switch]$Watch,
    [int]$DebounceSeconds = 5
)

$ErrorActionPreference = "Stop"
$RepoDir = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $RepoDir

$RemoteUrl = "https://github.com/ManjunathGowda6/Myfinance.git"
$GitName   = "ManjunathGowda6"
$GitEmail  = "manjunathd236@gmail.com"
$Branch    = "main"

function Find-Git {
    $cmd = Get-Command git -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $candidates = @(
        "C:\Program Files\Git\cmd\git.exe",
        "C:\Program Files (x86)\Git\cmd\git.exe",
        "$env:LOCALAPPDATA\Programs\Git\cmd\git.exe"
    )
    foreach ($p in $candidates) {
        if (Test-Path $p) { return $p }
    }
    throw "Git is not installed or not found. Install Git for Windows first: winget install Git.Git"
}

$GitExe = Find-Git

function Invoke-Git {
    param([string[]]$GitArgs)
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        & $GitExe -c core.safecrlf=false @GitArgs
        if ($LASTEXITCODE -ne 0) {
            throw "git $($GitArgs -join ' ') failed with exit code $LASTEXITCODE"
        }
    } finally {
        $ErrorActionPreference = $prevEap
    }
}

function Initialize-Repo {
    if (-not (Test-Path (Join-Path $RepoDir ".git"))) {
        Write-Host "[Init] Initializing Git repository..." -ForegroundColor Cyan
        Invoke-Git @("init", "-b", $Branch)
    }

    & $GitExe config user.name $GitName
    & $GitExe config user.email $GitEmail

    $currentRemote = & $GitExe remote get-url origin 2>$null
    if ($LASTEXITCODE -ne 0 -or -not $currentRemote) {
        Invoke-Git @("remote", "add", "origin", $RemoteUrl)
    } elseif ($currentRemote.Trim() -ne $RemoteUrl) {
        Invoke-Git @("remote", "set-url", "origin", $RemoteUrl)
    }

    $currentBranch = (& $GitExe rev-parse --abbrev-ref HEAD 2>$null)
    if ($currentBranch -and $currentBranch.Trim() -ne $Branch -and $currentBranch.Trim() -ne "HEAD") {
        Invoke-Git @("branch", "-M", $Branch)
    }
}

function Get-RenderHookUrl {
    if ($env:RENDER_DEPLOY_HOOK_URL) { return $env:RENDER_DEPLOY_HOOK_URL.Trim() }
    $envFile = Join-Path $RepoDir ".env"
    if (Test-Path $envFile) {
        foreach ($line in Get-Content $envFile) {
            $trimmed = $line.Trim()
            if ($trimmed -match "^RENDER_DEPLOY_HOOK_URL=(.+)$") {
                return $Matches[1].Trim()
            }
        }
    }
    return ""
}

function Sync-And-Push {
    param([string]$CommitMsg)

    # Safety check: never commit .env
    & $GitExe rm --cached --ignore-unmatch .env 2>$null | Out-Null

    Invoke-Git @("add", "-A")
    $status = & $GitExe status --porcelain
    if (-not $status) {
        Write-Host "[$(Get-Date -Format 'HH:mm:ss')] No changes to push." -ForegroundColor DarkGray
        return
    }

    if (-not $CommitMsg) {
        $CommitMsg = "Auto-update $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss') IST"
    }

    Write-Host "[$(Get-Date -Format 'HH:mm:ss')] Committing & pushing to GitHub ($Branch)..." -ForegroundColor Yellow
    Invoke-Git @("commit", "-m", $CommitMsg)
    Invoke-Git @("push", "-u", "origin", $Branch)
    Write-Host "[$(Get-Date -Format 'HH:mm:ss')] Pushed to $RemoteUrl (Render auto-deploy triggered)." -ForegroundColor Green

    $hookUrl = Get-RenderHookUrl
    if ($hookUrl) {
        try {
            Invoke-RestMethod -Method Post -Uri $hookUrl | Out-Null
            Write-Host "[$(Get-Date -Format 'HH:mm:ss')] Render Deploy Hook pinged." -ForegroundColor Green
        } catch {
            Write-Warning "Render Deploy Hook call failed: $_"
        }
    }
}

Initialize-Repo

if (-not $Watch) {
    Sync-And-Push -CommitMsg $Message
    exit 0
}

Write-Host "=========================================================" -ForegroundColor Cyan
Write-Host " Live Auto-Sync Active -> $RemoteUrl ($Branch)" -ForegroundColor Cyan
Write-Host " Watching: src/, pom.xml, Dockerfile, render.yaml, *.sql" -ForegroundColor Cyan
Write-Host " Press Ctrl+C to stop." -ForegroundColor Cyan
Write-Host "=========================================================" -ForegroundColor Cyan

# Initial sync if any uncommitted changes exist
Sync-And-Push -CommitMsg $Message

$watcher = New-Object System.IO.FileSystemWatcher
$watcher.Path = $RepoDir
$watcher.IncludeSubdirectories = $true
$watcher.EnableRaisingEvents = $true

$script:lastChange = $null
$ignoredPattern = "\\(\.git|target|\.mvn)\\|(^|\\)\.env($|\.)|\.log$"

$onChange = {
    $path = $Event.SourceEventArgs.FullPath
    if ($path -notmatch $ignoredPattern) {
        $script:lastChange = Get-Date
        Write-Host "[Change detected] $path" -ForegroundColor DarkCyan
    }
}

$handlers = @(
    Register-ObjectEvent $watcher Changed -Action $onChange
    Register-ObjectEvent $watcher Created -Action $onChange
    Register-ObjectEvent $watcher Deleted -Action $onChange
    Register-ObjectEvent $watcher Renamed -Action $onChange
)

try {
    while ($true) {
        Start-Sleep -Seconds 1
        if ($script:lastChange -and ((Get-Date) - $script:lastChange).TotalSeconds -ge $DebounceSeconds) {
            $script:lastChange = $null
            try {
                Sync-And-Push -CommitMsg ""
            } catch {
                Write-Warning "Sync failed: $_"
            }
        }
    }
} finally {
    foreach ($h in $handlers) { Unregister-Event -SubscriptionId $h.Id -ErrorAction SilentlyContinue }
    $watcher.Dispose()
}
