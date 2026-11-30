[CmdletBinding()]
param(
    [string]$Python = 'python.exe',
    [string]$OutputDirectory,
    [switch]$Verify,
    [switch]$Help
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$assets = Join-Path $repoRoot 'data/jianyu/src/main/assets'
if ($Help) {
    Write-Output 'pwsh -File tools/skill-knowledge/Build-LocalSkillIndex.ps1 [-Python python.exe] [-OutputDirectory <directory>] [-Verify]'
    Write-Output '需要 Python 及 numpy、onnxruntime、tokenizers。默认更新随 APK 打包的本地索引。'
    Write-Output '-Verify 校验现有索引和固定检索样本。'
    exit 0
}
if ($Verify) {
    & $Python -B (Join-Path $PSScriptRoot 'verify_local_index.py') $assets
    exit $LASTEXITCODE
}
if (-not $OutputDirectory) { $OutputDirectory = Join-Path $assets 'skill_knowledge_local' }
& $Python -B (Join-Path $PSScriptRoot 'build_local_index.py') $assets $OutputDirectory
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
