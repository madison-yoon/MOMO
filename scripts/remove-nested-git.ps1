param(
    [switch]$Apply
)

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
$found = @()
foreach ($folder in $targets) {
    $directory = Join-Path $repoRoot $folder
    if (-not (Test-Path -LiteralPath $directory -PathType Container)) { continue }
    $metadata = Join-Path $directory ".git"
    if (Test-Path -LiteralPath $metadata) {
        $found += [PSCustomObject]@{ Folder = $folder; Metadata = $metadata }
    }
}

if ($found.Count -eq 0) {
    Write-Host "하위 Git 메타데이터가 없습니다. 루트 MOMO 저장소만 존재합니다."
    exit 0
}

Write-Host "하위 Git 메타데이터 발견:"
$found | ForEach-Object { Write-Host " - $($_.Metadata)" }
if (-not $Apply) {
    Write-Host "탐지만 완료했습니다. 하위 저장소 이력이 불필요한지 확인한 뒤 -Apply를 지정하세요."
    exit 0
}

Write-Warning "하위 .git 메타데이터만 삭제합니다. 해당 하위 저장소의 독립 Git 이력은 보존되지 않습니다."
foreach ($item in $found) {
    Remove-Item -LiteralPath $item.Metadata -Recurse -Force
    Write-Host "삭제 완료: $($item.Metadata)"
}
Write-Host "소스 파일과 루트 MOMO/.git은 유지했습니다."
