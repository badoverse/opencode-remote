<#
opencode /remote helper for Windows.

Usage: opencode-remote.ps1 [start|pair|stop|status]

  start (default)  expose opencode on 0.0.0.0:4096; re-running only reports status
  pair             print a fresh one-time phone link for the running server
  stop             stop the bridge/server started by this helper
  status           show whether it is running, and its URL/password

When opencode's background service is running (the same server the TUI uses),
this bridges that service to the LAN with a small TCP forwarder instead of
starting a second opencode server. Two servers share one database but not one
event stream: prompts sent through a standalone server never reach clients of
the background service (and vice versa), which makes the phone look stuck.
If no background service is running (or OPENCODE_REMOTE_STANDALONE=1 is set),
it falls back to launching a detached `opencode serve` instead.

Env: OPENCODE_REMOTE_PORT (default 4096)
     OPENCODE_SERVICE_PORT (override the background service port)
     OPENCODE_SERVER_PASSWORD (fixed password for standalone mode)
     OPENCODE_REMOTE_STANDALONE=1 (always launch a separate server)
#>
param(
  [Parameter(Position = 0)]
  [string]$Command = 'start',

  [switch]$Bridge,
  [int]$ListenPort = 0,
  [int]$TargetPort = 0,
  [string]$StateDir = '',
  [string]$LogFile = '',

  [Parameter(ValueFromRemainingArguments = $true)]
  [string[]]$Rest
)

$ErrorActionPreference = 'Stop'
$HelperPath = $PSCommandPath
if (-not $HelperPath) { $HelperPath = $MyInvocation.MyCommand.Path }

$Port = if ($ListenPort -gt 0) { $ListenPort } elseif ($env:OPENCODE_REMOTE_PORT) { [int]$env:OPENCODE_REMOTE_PORT } else { 4096 }
$StateDir = if ($StateDir) { $StateDir } else { Join-Path $env:TEMP 'opencode-remote' }
$LogFile = if ($LogFile) { $LogFile } else { Join-Path $StateDir 'bridge.log' }

# ---------------------------------------------------------------------------
# Bridge process: raw TCP forwarder built on .NET sockets, compiled once with
# Add-Type. Full-duplex with half-close so SSE/WebSocket streams keep working.
# ---------------------------------------------------------------------------
function Invoke-TcpBridge {
  param([int]$ListenPort, [int]$TargetPort, [string]$LogPath)

  $source = @'
using System;
using System.Net;
using System.Net.Sockets;
using System.Threading;
using System.Threading.Tasks;

public class TcpBridge
{
    private readonly int listenPort;
    private readonly int targetPort;
    private TcpListener listener;
    private CancellationTokenSource cts;

    public TcpBridge(int listenPort, int targetPort)
    {
        this.listenPort = listenPort;
        this.targetPort = targetPort;
    }

    public void Start()
    {
        cts = new CancellationTokenSource();
        listener = new TcpListener(IPAddress.Any, listenPort);
        listener.Server.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
        listener.Start();
        Task.Run(() => AcceptLoop());
    }

    private async Task AcceptLoop()
    {
        while (!cts.IsCancellationRequested)
        {
            TcpClient client;
            try
            {
                client = await listener.AcceptTcpClientAsync().ConfigureAwait(false);
            }
            catch (ObjectDisposedException)
            {
                break;
            }
            catch (SocketException)
            {
                if (cts.IsCancellationRequested) break;
                continue;
            }
            catch (Exception)
            {
                if (cts.IsCancellationRequested) break;
                continue;
            }
            var ignored = Handle(client);
        }
    }

    private async Task Handle(TcpClient client)
    {
        TcpClient upstream = null;
        try
        {
            client.NoDelay = true;
            upstream = new TcpClient();
            upstream.NoDelay = true;
            await upstream.ConnectAsync("127.0.0.1", targetPort).ConfigureAwait(false);

            Socket clientSocket = client.Client;
            Socket upstreamSocket = upstream.Client;
            NetworkStream clientStream = client.GetStream();
            NetworkStream upstreamStream = upstream.GetStream();

            Task a = Pump(clientStream, upstreamStream, upstreamSocket);
            Task b = Pump(upstreamStream, clientStream, clientSocket);
            await Task.WhenAll(a, b).ConfigureAwait(false);
        }
        catch (Exception)
        {
        }
        finally
        {
            try { client.Close(); } catch { }
            try { if (upstream != null) upstream.Close(); } catch { }
        }
    }

    private static async Task Pump(NetworkStream from, NetworkStream to, Socket toSocket)
    {
        byte[] buffer = new byte[16384];
        try
        {
            while (true)
            {
                int n = await from.ReadAsync(buffer, 0, buffer.Length).ConfigureAwait(false);
                if (n <= 0) break;
                await to.WriteAsync(buffer, 0, n).ConfigureAwait(false);
            }
        }
        catch (Exception)
        {
        }
        try { toSocket.Shutdown(SocketShutdown.Send); } catch { }
    }
}
'@

  $dir = Split-Path -Parent $LogPath
  if ($dir) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
  try {
    Add-Type -TypeDefinition $source -Language CSharp
    $bridge = New-Object TcpBridge($ListenPort, $TargetPort)
    $bridge.Start()
    Add-Content -LiteralPath $LogPath -Value ("[{0}] listening on 0.0.0.0:{1} -> 127.0.0.1:{2} (pid {3})" -f (Get-Date -Format o), $ListenPort, $TargetPort, $PID)
    while ($true) { Start-Sleep -Seconds 3600 }
  } catch {
    Add-Content -LiteralPath $LogPath -Value ("[{0}] bridge error: {1}" -f (Get-Date -Format o), $_.Exception.Message)
    exit 1
  }
}

if ($Bridge) {
  Invoke-TcpBridge -ListenPort $Port -TargetPort $TargetPort -LogPath $LogFile
  exit 0
}

# ---------------------------------------------------------------------------
# Paths and small HTTP/TCP helpers
# ---------------------------------------------------------------------------
$PidFile = Join-Path $StateDir 'bridge.pid'
$PwFile = Join-Path $StateDir 'password'
$ConfigDir = Join-Path $env:USERPROFILE '.config\opencode'
$SavedPwFile = Join-Path $ConfigDir 'remote-password'
$LegacyPwFile = Join-Path $env:TEMP 'opencode-remote.pw'
New-Item -ItemType Directory -Force -Path $StateDir | Out-Null

$Exe = $null
try {
  $Exe = (Get-Process opencode -ErrorAction SilentlyContinue | Where-Object { $_.Path -and (Test-Path -LiteralPath $_.Path) } | Select-Object -First 1).Path
} catch {}
if (-not $Exe) {
  try { $Exe = (Get-Command opencode -ErrorAction SilentlyContinue).Source } catch {}
}
if (-not $Exe) {
  try { $Exe = (Get-Command opencode.exe -ErrorAction SilentlyContinue).Source } catch {}
}
if (-not $Exe) {
  $candidate = Join-Path $env:USERPROFILE 'Downloads\opencode-windows-x64\opencode.exe'
  if (Test-Path -LiteralPath $candidate) { $Exe = $candidate }
}

function Invoke-ApiRequest {
  param(
    [string]$BaseUrl,
    [string]$Password,
    [string]$Method = 'GET',
    [string]$Path = '/api/info',
    [int]$TimeoutMs = 2500
  )
  if (-not $BaseUrl -or -not $Password) { return $null }
  try {
    $req = [System.Net.HttpWebRequest]::Create($BaseUrl.TrimEnd('/') + $Path)
    $req.Method = $Method
    $req.Timeout = $TimeoutMs
    $req.ReadWriteTimeout = $TimeoutMs
    $req.Proxy = $null
    $req.KeepAlive = $false
    if ($Method -eq 'POST') { $req.ContentLength = 0 }
    $token = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes('opencode:' + $Password))
    $req.Headers['Authorization'] = 'Basic ' + $token
    $resp = $req.GetResponse()
    $reader = New-Object System.IO.StreamReader($resp.GetResponseStream())
    $body = $reader.ReadToEnd()
    $reader.Close()
    $resp.Close()
    return $body
  } catch {
    return $null
  }
}

function Test-Api {
  param([string]$BaseUrl, [string]$Password, [string]$Path = '/api/info', [int]$TimeoutMs = 2500)
  $body = Invoke-ApiRequest -BaseUrl $BaseUrl -Password $Password -Path $Path -TimeoutMs $TimeoutMs
  return ($null -ne $body)
}

function Get-ManagedService {
  $candidates = New-Object System.Collections.ArrayList
  $svcFile = Join-Path $env:USERPROFILE '.local\state\opencode\service.json'
  if (Test-Path -LiteralPath $svcFile) {
    try {
      $svc = Get-Content -LiteralPath $svcFile -Raw | ConvertFrom-Json
      if ($svc.url -and $svc.password) {
        [void]$candidates.Add([pscustomobject]@{
          Url = ([string]$svc.url).TrimEnd('/')
          Password = [string]$svc.password
        })
      }
    } catch {}
  }

  foreach ($candidate in @($candidates)) {
    $target = $candidate
    if ($env:OPENCODE_SERVICE_PORT) {
      try {
        $u = [Uri]$candidate.Url
        $target = [pscustomobject]@{
          Url = ("{0}://{1}:{2}" -f $u.Scheme, $u.Host, [int]$env:OPENCODE_SERVICE_PORT)
          Password = $candidate.Password
        }
      } catch {}
    }
    if (Test-Api -BaseUrl $target.Url -Password $target.Password) { return $target }
  }

  # Fallback to the CLI in case service.json is absent or stale.
  if ($Exe -and (Test-Path -LiteralPath $Exe)) {
    try {
      $status = & $Exe service status 2>$null | Select-Object -First 1
      if ($status -and ([string]$status -match '^https?://')) {
        $pw = & $Exe service get password 2>$null | Select-Object -First 1
        if ($pw) {
          $url = ([string]$status).Trim().TrimEnd('/')
          if ($env:OPENCODE_SERVICE_PORT) {
            try {
              $u = [Uri]$url
              $url = "{0}://{1}:{2}" -f $u.Scheme, $u.Host, [int]$env:OPENCODE_SERVICE_PORT
            } catch {}
          }
          if (Test-Api -BaseUrl $url -Password ([string]$pw)) {
            return [pscustomobject]@{ Url = $url; Password = [string]$pw }
          }
        }
      }
    } catch {}
  }
  return $null
}

function Get-SavedPassword {
  foreach ($file in @($PwFile, $SavedPwFile, $LegacyPwFile)) {
    if (Test-Path -LiteralPath $file) {
      $value = Get-Content -LiteralPath $file -Raw -ErrorAction SilentlyContinue
      if ($value) { return $value.Trim() }
    }
  }
  if ($env:OPENCODE_SERVER_PASSWORD) { return $env:OPENCODE_SERVER_PASSWORD }
  return ''
}

function Get-PortOwner {
  param([int]$PortNumber)
  $conn = Get-NetTCPConnection -LocalPort $PortNumber -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
  if (-not $conn) { return $null }
  $proc = Get-CimInstance Win32_Process -Filter "ProcessId=$($conn.OwningProcess)" -ErrorAction SilentlyContinue
  return [pscustomobject]@{
    Pid = [int]$conn.OwningProcess
    Name = if ($proc) { [string]$proc.Name } else { '' }
    CommandLine = if ($proc) { [string]$proc.CommandLine } else { '' }
  }
}

function Test-IsOurBridge {
  param($Owner)
  if (-not $Owner) { return $false }
  if ($Owner.Name -and $Owner.Name -ine 'powershell.exe' -and $Owner.Name -ine 'pwsh.exe') { return $false }
  if (Test-Path -LiteralPath $PidFile) {
    $savedPid = Get-Content -LiteralPath $PidFile -Raw -ErrorAction SilentlyContinue
    if ($savedPid -and ($savedPid.Trim() -eq [string]$Owner.Pid)) { return $true }
  }
  if (-not $Owner.CommandLine) { return $false }
  if ($Owner.CommandLine.IndexOf($HelperPath, [StringComparison]::OrdinalIgnoreCase) -ge 0) { return $true }
  return ($Owner.CommandLine -match '(?i)(^|\s)-Bridge(\s|$)')
}

function Test-IsStandaloneOpencode {
  param($Owner)
  if (-not $Owner -or -not $Owner.Name -or -not $Owner.CommandLine) { return $false }
  return ($Owner.Name -ieq 'opencode.exe' -and
    $Owner.CommandLine -match '(?i)\bserve\b' -and
    $Owner.CommandLine -notmatch '(?i)--service\b')
}

function Wait-PortFree {
  param([int]$PortNumber, [int]$Attempts = 20)
  for ($i = 0; $i -lt $Attempts; $i++) {
    if (-not (Get-NetTCPConnection -LocalPort $PortNumber -State Listen -ErrorAction SilentlyContinue)) { return $true }
    Start-Sleep -Milliseconds 250
  }
  return $false
}

function Start-DetachedPowerShell {
  param([string]$ScriptPath, [string[]]$ScriptArgs)
  $quoted = @()
  foreach ($arg in $ScriptArgs) {
    $s = [string]$arg
    if ($s -match '[\s"]') { $quoted += ('"' + ($s -replace '"', '\"') + '"') } else { $quoted += $s }
  }
  $argString = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File "' + $ScriptPath + '"'
  if ($quoted.Count -gt 0) { $argString += ' ' + ($quoted -join ' ') }
  $outFile = Join-Path $StateDir 'bridge.out.log'
  $errFile = Join-Path $StateDir 'bridge.err.log'
  Remove-Item -LiteralPath $outFile, $errFile -ErrorAction SilentlyContinue
  $ps = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
  # Start-Process with redirected output detaches the bridge from this shell's
  # pipe. Do not use WMI here: WmiPrvSE exits when idle and takes processes it
  # created with it (the bridge would stop working minutes later).
  $proc = Start-Process -FilePath $ps -ArgumentList $argString -WindowStyle Hidden -RedirectStandardOutput $outFile -RedirectStandardError $errFile -PassThru
  if (-not $proc) { throw 'could not launch detached PowerShell process' }
  return [int]$proc.Id
}

function Start-StandaloneServer {
  param([string]$ExePath, [int]$PortNumber, [string]$Password)
  if (-not $ExePath -or -not (Test-Path -LiteralPath $ExePath)) { throw 'opencode executable not found' }
  $outLog = Join-Path $StateDir 'server.log'
  $errLog = Join-Path $StateDir 'server.err.log'
  Remove-Item -LiteralPath $outLog, $errLog -ErrorAction SilentlyContinue
  $oldPw = $env:OPENCODE_SERVER_PASSWORD
  try {
    $env:OPENCODE_SERVER_PASSWORD = $Password
    $proc = Start-Process -FilePath $ExePath -ArgumentList @('serve', '--hostname', '0.0.0.0', '--port', "$PortNumber") -WindowStyle Hidden -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru
  } finally {
    if ($null -eq $oldPw) {
      Remove-Item Env:OPENCODE_SERVER_PASSWORD -ErrorAction SilentlyContinue
    } else {
      $env:OPENCODE_SERVER_PASSWORD = $oldPw
    }
  }
  if (-not $proc) { throw 'could not launch standalone server' }
  return [int]$proc.Id
}

function Get-LanIp {
  $ip = $null
  $ip = (Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
    Where-Object {
      $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' -and
      $_.InterfaceAlias -notmatch 'vEthernet|WSL|Docker|Loopback|Hyper-V|Virtual|Default Switch' -and
      $_.PrefixOrigin -ne 'WellKnown'
    } | Select-Object -First 1).IPAddress
  if (-not $ip) {
    $route = Get-NetRoute -DestinationPrefix '0.0.0.0/0' -ErrorAction SilentlyContinue | Sort-Object RouteMetric, InterfaceMetric | Select-Object -First 1
    if ($route) {
      $ip = (Get-NetIPAddress -AddressFamily IPv4 -InterfaceIndex $route.ifIndex -ErrorAction SilentlyContinue | Select-Object -First 1).IPAddress
    }
  }
  return [string]$ip
}

function Get-TailscaleIp {
  $cmd = Get-Command tailscale -ErrorAction SilentlyContinue
  if (-not $cmd) { return '' }
  try {
    $out = & $cmd.Source ip -4 2>$null | Select-Object -First 1
    if ($out) { return ([string]$out).Trim() }
  } catch {}
  return ''
}

function Save-Password {
  param([string]$Password)
  Set-Content -LiteralPath $PwFile -Value $Password -NoNewline
  New-Item -ItemType Directory -Force -Path $ConfigDir | Out-Null
  Set-Content -LiteralPath $SavedPwFile -Value $Password -NoNewline
}

# ---------------------------------------------------------------------------
# Actions
# ---------------------------------------------------------------------------
function Start-Remote {
  $standaloneForced = ($env:OPENCODE_REMOTE_STANDALONE -eq '1')
  $managed = $null
  if (-not $standaloneForced) { $managed = Get-ManagedService }
  $mode = if ($managed) { 'bridge' } else { 'standalone' }

  $wasRunning = $false
  $replacedLegacy = $false
  $password = ''
  $owner = Get-PortOwner -PortNumber $Port

  if ($owner) {
    $saved = Get-SavedPassword
    if ($mode -eq 'bridge') {
      $healthy = Test-Api -BaseUrl "http://127.0.0.1:$Port" -Password $managed.Password
      if ((Test-IsOurBridge $owner) -and $healthy) {
        $wasRunning = $true
        $password = $managed.Password
      } elseif ((Test-IsOurBridge $owner) -or (Test-IsStandaloneOpencode $owner)) {
        # A stale bridge or the old standalone server (split-brain: no shared
        # event stream with the TUI). Replace it with a bridge to managed svc.
        if (Test-IsStandaloneOpencode $owner) { $replacedLegacy = $true }
        Stop-Process -Id $owner.Pid -Force -ErrorAction SilentlyContinue
        if (-not (Wait-PortFree -PortNumber $Port)) { throw "port $Port is still in use by pid $($owner.Pid)" }
        $owner = $null
      } elseif ($saved -and (Test-Api -BaseUrl "http://127.0.0.1:$Port" -Password $saved)) {
        $wasRunning = $true
        $password = $saved
      } elseif ($healthy) {
        $wasRunning = $true
        $password = $managed.Password
      } else {
        Write-Output "error: port $Port is already in use by $($owner.Name) (pid $($owner.Pid)); not touching it"
        exit 1
      }
    } else {
      if ($saved -and (Test-Api -BaseUrl "http://127.0.0.1:$Port" -Password $saved)) {
        $wasRunning = $true
        $password = $saved
      } elseif ((Test-IsOurBridge $owner) -or (Test-IsStandaloneOpencode $owner)) {
        Stop-Process -Id $owner.Pid -Force -ErrorAction SilentlyContinue
        if (-not (Wait-PortFree -PortNumber $Port)) { throw "port $Port is still in use by pid $($owner.Pid)" }
        $owner = $null
      } else {
        Write-Output "error: port $Port is already in use by $($owner.Name) (pid $($owner.Pid)); not touching it"
        exit 1
      }
    }
  }

  if (-not $wasRunning) {
    if ($mode -eq 'bridge') {
      $password = $managed.Password
      Save-Password -Password $password
      $targetPort = ([Uri]$managed.Url).Port
      Remove-Item -LiteralPath $LogFile -ErrorAction SilentlyContinue
      $procId = Start-DetachedPowerShell -ScriptPath $HelperPath -ScriptArgs @(
        '-Bridge',
        '-ListenPort', "$Port",
        '-TargetPort', "$targetPort",
        '-StateDir', $StateDir,
        '-LogFile', $LogFile
      )
      Set-Content -LiteralPath $PidFile -Value $procId -NoNewline

      $ok = $false
      for ($n = 0; $n -lt 48; $n++) {
        if (Test-Api -BaseUrl "http://127.0.0.1:$Port" -Password $password -TimeoutMs 1000) { $ok = $true; break }
        if (-not (Get-Process -Id $procId -ErrorAction SilentlyContinue)) { break }
        Start-Sleep -Milliseconds 250
      }
      if (-not $ok) {
        Write-Output "error: LAN bridge did not start"
        if (Test-Path -LiteralPath $LogFile) {
          $text = Get-Content -LiteralPath $LogFile -Raw -ErrorAction SilentlyContinue
          if ($text) { Write-Output $text.Trim() }
        }
        exit 1
      }
    } else {
      if ($env:OPENCODE_SERVER_PASSWORD) { $password = $env:OPENCODE_SERVER_PASSWORD }
      if (-not $password) { $password = Get-SavedPassword }
      if (-not $password) { $password = ([guid]::NewGuid().ToString('N')).Substring(0, 16) }
      Save-Password -Password $password
      [void](Start-StandaloneServer -ExePath $Exe -PortNumber $Port -Password $password)

      $ok = $false
      for ($n = 0; $n -lt 48; $n++) {
        if (Test-Api -BaseUrl "http://127.0.0.1:$Port" -Password $password -TimeoutMs 1000) { $ok = $true; break }
        Start-Sleep -Milliseconds 250
      }
      if (-not $ok) {
        Write-Output "error: standalone server did not start"
        foreach ($f in @((Join-Path $StateDir 'server.log'), (Join-Path $StateDir 'server.err.log'))) {
          if (Test-Path -LiteralPath $f) {
            $text = Get-Content -LiteralPath $f -Raw -ErrorAction SilentlyContinue
            if ($text) { Write-Output $text.Trim() }
          }
        }
        exit 1
      }
    }
  }

  $ip = Get-LanIp
  $ts = Get-TailscaleIp
  if ($wasRunning) { Write-Output 'Already hosting.' }
  if ($replacedLegacy) { Write-Output "Replaced the old standalone server on port $Port with a bridge to the running opencode service." }
  if ($mode -eq 'bridge') {
    Write-Output "Mode:       bridged to running opencode service ($($managed.Url))"
  } else {
    Write-Output 'Mode:       standalone opencode server (no background service found)'
  }
  Write-Output "Local URL:  http://127.0.0.1:$Port"
  Write-Output "LAN URL:    http://$ip`:$Port"
  if ($ts) { Write-Output "Tailscale:  http://$ts`:$Port" }
  Write-Output 'Username:   opencode'
  Write-Output "Password:   $password"
}

function Stop-Remote {
  $owner = Get-PortOwner -PortNumber $Port
  $stopped = $false
  if ($owner) {
    if ((Test-IsOurBridge $owner) -or (Test-IsStandaloneOpencode $owner)) {
      Stop-Process -Id $owner.Pid -Force -ErrorAction SilentlyContinue
      [void](Wait-PortFree -PortNumber $Port)
      Write-Output "stopped opencode remote bridge/server (pid $($owner.Pid))"
      $stopped = $true
    } else {
      Write-Output "port $Port is in use by $($owner.Name) (pid $($owner.Pid)) but not by this helper; not touching it"
      return
    }
  }
  Remove-Item -LiteralPath $PidFile -ErrorAction SilentlyContinue
  if ($stopped) {
    Write-Output 'remote access closed'
  } else {
    Write-Output 'no opencode remote server running'
  }
}

function Show-Status {
  $owner = Get-PortOwner -PortNumber $Port
  if (-not $owner) {
    Write-Output 'not running'
    return
  }
  $password = ''
  $managed = $null
  if ($env:OPENCODE_REMOTE_STANDALONE -ne '1') { $managed = Get-ManagedService }
  if ($managed -and (Test-Api -BaseUrl "http://127.0.0.1:$Port" -Password $managed.Password)) {
    $password = $managed.Password
  } else {
    $saved = Get-SavedPassword
    if ($saved -and (Test-Api -BaseUrl "http://127.0.0.1:$Port" -Password $saved)) { $password = $saved }
  }
  if (-not $password) { $password = 'unknown' }
  $ip = Get-LanIp
  $ts = Get-TailscaleIp
  Write-Output "running on 0.0.0.0:$Port"
  Write-Output "Local URL:  http://127.0.0.1:$Port"
  Write-Output "LAN URL:    http://$ip`:$Port"
  if ($ts) { Write-Output "Tailscale:  http://$ts`:$Port" }
  Write-Output 'Username:   opencode'
  Write-Output "Password:   $password"
}

function New-PairLink {
  $owner = Get-PortOwner -PortNumber $Port
  if (-not $owner) {
    Write-Output 'error: server is not running; start it with /remote first'
    exit 1
  }
  $passwords = @()
  $saved = Get-SavedPassword
  if ($saved) { $passwords += $saved }
  $managed = $null
  if ($env:OPENCODE_REMOTE_STANDALONE -ne '1') { $managed = Get-ManagedService }
  if ($managed) { $passwords += $managed.Password }

  $code = ''
  foreach ($pw in ($passwords | Select-Object -Unique)) {
    $body = Invoke-ApiRequest -BaseUrl "http://127.0.0.1:$Port" -Password $pw -Method 'POST' -Path '/api/pair' -TimeoutMs 4000
    if ($body) {
      try {
        $json = $body | ConvertFrom-Json
        if ($json.code) { $code = [string]$json.code; break }
      } catch {}
    }
  }
  if (-not $code) {
    Write-Output 'error: could not get a pairing code from the server'
    exit 1
  }
  $ip = Get-LanIp
  Write-Output "Phone link:  http://$ip`:$Port/auth/connect/$code"
  Write-Output '             (single use, valid 5 minutes; signs the phone in for 30 days)'
}

switch ($Command.ToLowerInvariant()) {
  'start' { Start-Remote }
  'pair' { New-PairLink }
  'stop' { Stop-Remote }
  'status' { Show-Status }
  default {
    Write-Output 'usage: opencode-remote.ps1 [start|pair|stop|status]'
    exit 2
  }
}
