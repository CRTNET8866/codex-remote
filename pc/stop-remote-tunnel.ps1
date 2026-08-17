#Requires -Version 5.1
# 停止公网隧道
$remoteDir = Join-Path $env:USERPROFILE '.codex\remote'
$pidFile = Join-Path $remoteDir 'tunnel.pid'
$stopped = $false
if (Test-Path $pidFile) {
    $pid2 = [int](Get-Content $pidFile -Raw)
    $p = Get-Process -Id $pid2 -ErrorAction SilentlyContinue
    if ($p) { Stop-Process -Id $pid2 -Force; Write-Host "已停止隧道 (PID $pid2)"; $stopped = $true }
    Remove-Item $pidFile -Force -ErrorAction SilentlyContinue
}
if (-not $stopped) { Write-Host '隧道未在运行。' -ForegroundColor Yellow }