# Run from any PowerShell location; this script removes only nested Git metadata.
# The root MOMO/.git directory is validated and explicitly preserved.
$ErrorActionPreference = "Stop"
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$rootGit = (& git -C $repoRoot rev-parse --show-toplevel 2>$null)
if ($LASTEXITCODE -ne 0 -or -not $rootGit) {
    throw "MOMO 루트 Git 저장소에서 실행해야 합니다."
}

$rootGit = [System.IO.Path]::GetFullPath($rootGit.Trim())
if ($rootGit.TrimEnd("\") -ne $repoRoot.TrimEnd("\")) {
    throw "현재 위치가 MOMO 저장소 루트가 아닙니다. 루트 .git은 변경하지 않습니다."
}

$targets = @("momo-backend", "momo-frontend", "MOMO-RAG")
$removed = @()
foreach ($folder in $targets) {
    $directory = Join-Path $repoRoot $folder
    if (-not (Test-Path -LiteralPath $directory -PathType Container)) {
        continue
    }

    $metadata = Join-Path $directory ".git"
    if (-not (Test-Path -LiteralPath $metadata)) {
        continue
    }

    # Remove only the nested repository metadata. Keep every application source file.
    Remove-Item -LiteralPath $metadata -Recurse -Force
    $removed += $metadata
    Write-Host "하위 Git 메타데이터 삭제: $metadata"
}

if ($removed.Count -eq 0) {
    Write-Host "삭제할 하위 .git이 없습니다."
} else {
    Write-Host "하위 .git $($removed.Count)개를 삭제했습니다."
}
Write-Host "루트 MOMO/.git과 모든 소스 파일은 유지했습니다."
