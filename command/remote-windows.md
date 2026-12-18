---
description: Start opencode's web server on your LAN and print a URL to control it from another device
agent: build
---

> Windows only. Copy this file to `remote.md` on Windows.

Start opencode's web server bound to `0.0.0.0` so the user can control this from a phone or another computer.

Run exactly this PowerShell command with the bash tool (do not modify it), then report the printed URLs, username, and password back to the user in a short summary. It launches the server fully detached (via WMI) so it does not hold this shell's pipe, and it picks the real LAN adapter instead of a virtual switch:

```powershell
$port = 4096
$log = Join-Path $env:TEMP 'opencode-remote.log'
$err = Join-Path $env:TEMP 'opencode-remote.err.log'
$pwfile = Join-Path $env:TEMP 'opencode-remote.pw'
$wrapper = Join-Path $env:TEMP 'opencode-remote-launch.cmd'
$cmd = Get-Command opencode -ErrorAction SilentlyContinue
if ($cmd) {
  $exe = Join-Path (Split-Path $cmd.Source) 'node_modules\opencode-ai\bin\opencode.exe'
  if (-not (Test-Path -LiteralPath $exe)) { $exe = $cmd.Source }
} else {
  $exe = (Get-Process opencode -ErrorAction SilentlyContinue |
    Where-Object { $_.Path -and (Test-Path -LiteralPath $_.Path) } |
    Select-Object -First 1).Path
}
if (-not $exe -or -not (Test-Path -LiteralPath $exe)) {
  Write-Error 'opencode.exe not found. Add opencode to PATH, or start /remote from an opencode launched from its install folder.'
  exit 1
}
try { $exe = (New-Object -ComObject Scripting.FileSystemObject).GetFile($exe).ShortPath } catch {}

$already = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue
if ($already) {
  $password = if (Test-Path -LiteralPath $pwfile) { Get-Content -LiteralPath $pwfile -Raw } else { '(unknown - a server was already running)' }
} else {
  if (-not $env:OPENCODE_SERVER_PASSWORD) {
    $env:OPENCODE_SERVER_PASSWORD = ([guid]::NewGuid().ToString('N')).Substring(0, 16)
  }
  $password = $env:OPENCODE_SERVER_PASSWORD
  Set-Content -LiteralPath $pwfile -Value $password -NoNewline

  Remove-Item -LiteralPath $log, $err -ErrorAction SilentlyContinue
  $cmd = "@echo off`r`nset `"OPENCODE_SERVER_PASSWORD=$password`"`r`n`"$exe`" serve --hostname 0.0.0.0 --port $port 1>`"$log`" 2>`"$err`"`r`n"
  Set-Content -LiteralPath $wrapper -Value $cmd -Encoding ASCII
  Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments @{ CommandLine = "cmd.exe /c `"$wrapper`"" } | Out-Null
  Start-Sleep -Seconds 4
}

$ip = (Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
  Where-Object {
    $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' -and
    $_.InterfaceAlias -notmatch 'vEthernet|WSL|Docker|Loopback|Hyper-V|Virtual|Default Switch' -and
    $_.PrefixOrigin -ne 'WellKnown'
  } | Select-Object -First 1).IPAddress
if (-not $ip) {
  $route = Get-NetRoute -DestinationPrefix '0.0.0.0/0' -ErrorAction SilentlyContinue | Sort-Object RouteMetric, InterfaceMetric | Select-Object -First 1
  if ($route) { $ip = (Get-NetIPAddress -AddressFamily IPv4 -InterfaceIndex $route.ifIndex -ErrorAction SilentlyContinue | Select-Object -First 1).IPAddress }
}
Write-Output "Local URL:  http://127.0.0.1:$port"
Write-Output "LAN URL:    http://$ip`:$port"
Write-Output "Username:   opencode"
Write-Output "Password:   $password"
```

Notes to convey:
- The LAN URL only works while both devices are on the same network. For access from anywhere, the user must expose the port through a tunnel/VPN or upgrade to a build that has its native `opencode pair --remote`.
- To use a fixed password next time, set `$env:OPENCODE_SERVER_PASSWORD` before starting the server.
- To stop the server later, run `Get-NetTCPConnection -LocalPort 4096 -State Listen | ForEach-Object { Stop-Process -Id $_.OwningProcess }`. This stops only the LAN server; `Get-Process opencode | Stop-Process` would also kill your local TUI and background service.
