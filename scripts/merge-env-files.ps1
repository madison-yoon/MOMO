# Merge legacy backend, frontend, and RAG .env files into the single MOMO root .env.
# Existing values are backed up outside the repository before legacy files are removed.
$ErrorActionPreference = "Stop"

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$gitRoot = (& git -C $repoRoot rev-parse --show-toplevel 2>$null)
if ($LASTEXITCODE -ne 0 -or -not $gitRoot) {
    throw "MOMO 루트 Git 저장소에서 실행해야 합니다."
}
$gitRoot = [System.IO.Path]::GetFullPath($gitRoot.Trim())
if ($gitRoot.TrimEnd("\") -ne $repoRoot.TrimEnd("\")) {
    throw "스크립트가 MOMO 저장소 루트 안에 있는지 확인하세요."
}

$templatePath = Join-Path $repoRoot ".env.example"
$rootEnvPath = Join-Path $repoRoot ".env"
$legacyPaths = @(
    (Join-Path $repoRoot "momo-backend/.env"),
    (Join-Path $repoRoot "momo-frontend/.env"),
    (Join-Path $repoRoot "MOMO-RAG/.env")
)
if (-not (Test-Path -LiteralPath $templatePath -PathType Leaf)) {
    throw "루트 .env.example 파일을 찾을 수 없습니다."
}

$sourcePaths = @()
if (Test-Path -LiteralPath $rootEnvPath -PathType Leaf) {
    $sourcePaths += $rootEnvPath
}
$sourcePaths += $legacyPaths | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf }

$values = [ordered]@{}
$origins = @{}
$conflicts = [System.Collections.Generic.List[string]]::new()

foreach ($file in $sourcePaths) {
    foreach ($line in [System.IO.File]::ReadAllLines($file)) {
        if ($line -match '^\s*(#|$)') { continue }
        if ($line -notmatch '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=(.*)$') { continue }

        $key = $matches[1]
        $value = $matches[2].Trim()
        # Spring and Python historically used two names for the same secret.
        if ($key -eq "RAG_SERVICE_TOKEN") { $key = "SERVICE_TOKEN" }

        if (-not $values.Contains($key)) {
            $values[$key] = $value
            $origins[$key] = $file
            continue
        }

        $existing = [string]$values[$key]
        if ($existing -and $value -and $existing -cne $value) {
            if (-not $conflicts.Contains($key)) { $conflicts.Add($key) }
            continue
        }
        if (-not $existing -and $value) {
            $values[$key] = $value
            $origins[$key] = $file
        }
    }
}

if ($conflicts.Count -gt 0) {
    $names = $conflicts -join ", "
    throw "서로 다른 값이 있는 환경변수: $names. 기존 파일은 삭제하지 않았습니다. 같은 키의 값을 직접 정리한 뒤 다시 실행하세요."
}

$templateLines = [System.IO.File]::ReadAllLines($templatePath)
$outputLines = [System.Collections.Generic.List[string]]::new()
$usedKeys = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::Ordinal)
foreach ($line in $templateLines) {
    if ($line -match '^([A-Za-z_][A-Za-z0-9_]*)=.*$') {
        $key = $matches[1]
        if ($values.Contains($key)) {
            $outputLines.Add("$key=$($values[$key])")
            [void]$usedKeys.Add($key)
        } else {
            $outputLines.Add($line)
            [void]$usedKeys.Add($key)
        }
    } else {
        $outputLines.Add($line)
    }
}
foreach ($key in $values.Keys) {
    if (-not $usedKeys.Contains([string]$key)) {
        $outputLines.Add("$key=$($values[$key])")
    }
}

$timestamp = Get-Date -Format "yyyyMMdd-HHmmss"
$backupDir = Join-Path (Split-Path $repoRoot -Parent) "momo-env-backup-$timestamp"
if ($sourcePaths.Count -gt 0) {
    New-Item -ItemType Directory -Path $backupDir -Force | Out-Null
    foreach ($file in $sourcePaths) {
        $relative = $file.Substring($repoRoot.Length).TrimStart("\", "/")
        $backupName = $relative -replace "[/\\]", "__"
        Copy-Item -LiteralPath $file -Destination (Join-Path $backupDir $backupName) -Force
    }
}

$tempPath = "$rootEnvPath.tmp"
$utf8NoBom = [System.Text.UTF8Encoding]::new($false)
[System.IO.File]::WriteAllText($tempPath, ($outputLines -join [Environment]::NewLine) + [Environment]::NewLine, $utf8NoBom)
Move-Item -LiteralPath $tempPath -Destination $rootEnvPath -Force

foreach ($file in $legacyPaths) {
    if (Test-Path -LiteralPath $file -PathType Leaf) {
        Remove-Item -LiteralPath $file -Force
    }
}

Write-Host "루트 .env 통합 완료: $rootEnvPath"
if ($backupDir -and (Test-Path -LiteralPath $backupDir)) {
    Write-Host "기존 환경 파일 백업: $backupDir"
}
Write-Host "하위 .env 파일을 제거했습니다. 환경변수 값은 출력하지 않았습니다."
