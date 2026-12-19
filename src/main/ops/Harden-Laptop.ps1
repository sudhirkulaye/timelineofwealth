<#
.SYNOPSIS
  Basic firewall hardening for a laptop that hosts the sudhirkulaye.com site behind Cloudflare. Run on each laptop.

.DESCRIPTION
  Without -Apply it only reports; nothing changes. With -Apply (PowerShell run as Administrator) it:
    1. Port 80 (the site): accepts connections only from Cloudflare's addresses and your home network, so nobody
       can skip Cloudflare by typing your IP address. Cloudflare's list is downloaded from cloudflare.com.
    2. Java and IntelliJ: switches off the old "allow on every port" firewall rules and blocks every other port
       (LiveReload 35729, debugger and test ports such as 8089 can no longer be reached from the network).
       This laptop itself can still open http://localhost:8089.
    3. MySQL (3306): switches off the "Port 3306" rule and blocks 3306 from the network. The site and Workbench on
       this laptop still connect, because the firewall does not filter connections to localhost.
  Every rule it adds is in the group "TOW Hardening"; every rule it switches off is listed in
  C:\ShareFolder\Hardening\disabled-rules-<COMPUTERNAME>.txt.  -Undo removes the added rules and switches the
  listed rules back on.  Safe to run again (for example when Cloudflare changes its addresses).

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\Harden-Laptop.ps1            # report only
  powershell -ExecutionPolicy Bypass -File .\Harden-Laptop.ps1 -Apply     # make the changes (as Administrator)
  powershell -ExecutionPolicy Bypass -File .\Harden-Laptop.ps1 -Undo      # put things back (as Administrator)
#>
param([switch]$Apply, [switch]$Undo)

$ErrorActionPreference = 'Stop'
$Group   = 'TOW Hardening'
$LogDir  = 'C:\ShareFolder\Hardening'
$LogFile = Join-Path $LogDir ("disabled-rules-{0}.txt" -f $env:COMPUTERNAME)

# Cloudflare addresses as of December 2026; the live list is downloaded when possible.
$CloudflareFallback = @(
    '173.245.48.0/20','103.21.244.0/22','103.22.200.0/22','103.31.4.0/22','141.101.64.0/18','108.162.192.0/18',
    '190.93.240.0/20','188.114.96.0/20','197.234.240.0/22','198.41.128.0/17','162.158.0.0/15','104.16.0.0/13',
    '104.24.0.0/14','172.64.0.0/13','131.0.72.0/22',
    '2400:cb00::/32','2606:4700::/32','2803:f800::/32','2405:b500::/32','2405:8100::/32','2a06:98c0::/29','2c0f:f248::/32'
)

function Say($text, $color = 'Gray') { Write-Host $text -ForegroundColor $color }
function IsAdmin {
    ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole(
        [Security.Principal.WindowsBuiltInRole]::Administrator)
}

function Get-CloudflareRanges {
    try {
        [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
        $v4 = (Invoke-WebRequest -UseBasicParsing -TimeoutSec 20 'https://www.cloudflare.com/ips-v4').Content -split '\s+' | Where-Object { $_ }
        $v6 = (Invoke-WebRequest -UseBasicParsing -TimeoutSec 20 'https://www.cloudflare.com/ips-v6').Content -split '\s+' | Where-Object { $_ }
        if ($v4.Count -ge 10 -and $v6.Count -ge 5) { Say "  Cloudflare address list downloaded ($($v4.Count) IPv4, $($v6.Count) IPv6)."; return @($v4 + $v6) }
    } catch { Say "  Could not download Cloudflare's list ($($_.Exception.Message)); using the built-in copy." 'Yellow' }
    return $CloudflareFallback
}

function Get-JavaPrograms {
    $list = New-Object System.Collections.Generic.List[string]
    foreach ($root in @("$env:ProgramFiles\Java", "${env:ProgramFiles(x86)}\Java", "$env:ProgramFiles\Eclipse Adoptium", "$env:ProgramFiles\Zulu")) {
        if (Test-Path $root) {
            Get-ChildItem $root -Recurse -Filter java.exe -ErrorAction SilentlyContinue | ForEach-Object { $list.Add($_.FullName) }
        }
    }
    $cmd = Get-Command java -ErrorAction SilentlyContinue
    if ($cmd) { $list.Add($cmd.Source) }
    Get-ChildItem "$env:ProgramFiles\JetBrains" -Recurse -Include java.exe, idea64.exe -ErrorAction SilentlyContinue | ForEach-Object { $list.Add($_.FullName) }
    $list | ForEach-Object { $_.ToLower() } | Sort-Object -Unique
}

function Get-RiskyAllowRules {
    # enabled inbound allow rules that open Java, IntelliJ or MySQL (by program) or port 3306
    $out = @()
    foreach ($r in Get-NetFirewallRule -Direction Inbound -Enabled True -Action Allow) {
        if ($r.Group -eq $Group) { continue }
        $prog = ($r | Get-NetFirewallApplicationFilter).Program
        $port = ($r | Get-NetFirewallPortFilter).LocalPort
        if ($prog -match '\\(java|javaw|idea64|mysqld)\.exe$' -or $port -contains '3306') {
            $out += [pscustomobject]@{ Name = $r.Name; DisplayName = $r.DisplayName; Profile = "$($r.Profile)"; Program = $prog; Port = ($port -join ',') }
        }
    }
    $out
}

function Show-Report {
    Say "`n== Listening on the network (not only this laptop)" 'Cyan'
    Get-NetTCPConnection -State Listen | Where-Object { $_.LocalAddress -in @('0.0.0.0', '::') } | Sort-Object LocalPort -Unique | ForEach-Object {
        $p = Get-Process -Id $_.OwningProcess -ErrorAction SilentlyContinue
        Say ("  port {0,-6} {1}" -f $_.LocalPort, $p.ProcessName)
    }
    Say "`n== Firewall" 'Cyan'
    Get-NetFirewallProfile | ForEach-Object { Say ("  {0,-8} on={1}" -f $_.Name, $_.Enabled) }
    Get-NetConnectionProfile | ForEach-Object { Say ("  network '{0}' is {1}" -f $_.InterfaceAlias, $_.NetworkCategory) }
    Say "`n== Rules that open Java, IntelliJ or MySQL to the network (switched off by -Apply)" 'Cyan'
    $risky = @(Get-RiskyAllowRules)
    if ($risky.Count -eq 0) { Say '  none' 'Green' } else { $risky | ForEach-Object { Say ("  {0}  [{1}]  port={2}  {3}" -f $_.DisplayName, $_.Profile, $_.Port, $_.Program) 'Yellow' } }
    Say "`n== Rules added by this script" 'Cyan'
    $mine = @(Get-NetFirewallRule -Group $Group -ErrorAction SilentlyContinue)
    if ($mine.Count -eq 0) { Say '  none yet' } else { $mine | ForEach-Object { Say ("  {0} ({1})" -f $_.DisplayName, $_.Action) 'Green' } }
}

# ------------------------------------------------------------------ run
Say ("Laptop: {0}   mode: {1}" -f $env:COMPUTERNAME, $(if ($Undo) { 'UNDO' } elseif ($Apply) { 'APPLY' } else { 'report only (add -Apply to change)' })) 'White'

if (($Apply -or $Undo) -and -not (IsAdmin)) {
    Say "`nRun PowerShell as Administrator for -Apply or -Undo (Start menu > PowerShell > Run as administrator)." 'Red'
    exit 1
}

if ($Undo) {
    Get-NetFirewallRule -Group $Group -ErrorAction SilentlyContinue | Remove-NetFirewallRule
    Say '  Removed the TOW Hardening rules.'
    if (Test-Path $LogFile) {
        Get-Content $LogFile | Where-Object { $_ } | ForEach-Object {
            try { Enable-NetFirewallRule -Name $_; Say "  Switched back on: $_" } catch { Say "  Not found: $_" 'Yellow' }
        }
        Remove-Item $LogFile
    }
    Show-Report
    exit 0
}

if ($Apply) {
    New-Item -ItemType Directory -Force -Path $LogDir | Out-Null
    $cf = Get-CloudflareRanges
    $java = @(Get-JavaPrograms)

    # start clean so a re-run does not pile up rules
    Get-NetFirewallRule -Group $Group -ErrorAction SilentlyContinue | Remove-NetFirewallRule

    # 1. port 80 only from Cloudflare and the home network
    New-NetFirewallRule -Group $Group -DisplayName 'TOW site port 80 from Cloudflare and home network' -Direction Inbound `
        -Action Allow -Protocol TCP -LocalPort 80 -RemoteAddress (@('LocalSubnet') + $cf) -Profile Any | Out-Null
    Say '  Port 80: allowed from Cloudflare and your home network only.' 'Green'

    # 2. switch off broad Java / IntelliJ / MySQL allow rules (names saved for -Undo)
    foreach ($r in @(Get-RiskyAllowRules)) {
        Disable-NetFirewallRule -Name $r.Name
        Add-Content -Path $LogFile -Value $r.Name
        Say ("  Switched off: {0} [{1}] {2}" -f $r.DisplayName, $r.Profile, $r.Program)
    }

    # 2b. Java and IntelliJ: block every port except 80. Block rules win over allow rules, so a later
    #     "Allow access" pop-up for Java cannot reopen these ports.
    foreach ($p in $java) {
        $leaf = Split-Path $p -Leaf
        if ($leaf -eq 'java.exe') {
            New-NetFirewallRule -Group $Group -DisplayName "TOW block other ports: $p" -Direction Inbound -Action Block `
                -Program $p -Protocol TCP -LocalPort '1-79', '81-65535' -Profile Any | Out-Null
        } else {
            New-NetFirewallRule -Group $Group -DisplayName "TOW block TCP: $p" -Direction Inbound -Action Block `
                -Program $p -Protocol TCP -Profile Any | Out-Null
        }
        New-NetFirewallRule -Group $Group -DisplayName "TOW block UDP: $p" -Direction Inbound -Action Block `
            -Program $p -Protocol UDP -Profile Any | Out-Null
    }
    Say ("  Java/IntelliJ: other ports blocked for {0} programs." -f $java.Count) 'Green'

    # 3. MySQL from the network
    New-NetFirewallRule -Group $Group -DisplayName 'TOW block MySQL 3306 from network' -Direction Inbound -Action Block `
        -Protocol TCP -LocalPort 3306, 33060 -Profile Any | Out-Null
    Say '  MySQL 3306/33060: blocked from the network (this laptop still connects).' 'Green'
}

Show-Report
if (-not $Apply) { Say "`nNothing was changed. Run again with -Apply as Administrator to make the changes." 'White' }
