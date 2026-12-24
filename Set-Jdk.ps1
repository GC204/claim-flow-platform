<#
.SYNOPSIS
  Switch between JDK 17, 21 and 25.
.EXAMPLE
  .\Set-Jdk.ps1 21                  # this PowerShell window only
  .\Set-Jdk.ps1 17 -Scope User      # remember for your account
  .\Set-Jdk.ps1 25 -Scope Machine   # system-wide (run as Administrator)
#>
param(
    [Parameter(Mandatory)][ValidateSet('17', '21', '25')][string]$Version,
    [ValidateSet('Session', 'User', 'Machine')][string]$Scope = 'Session'
)
$ErrorActionPreference = 'Stop'

# If auto-detection fails, put exact paths here, e.g. '21' = 'D:\Java\my-jdk-folder'
$Overrides = @{ }

function Find-Jdk([string]$v) {
    if ($Overrides[$v]) { return $Overrides[$v] }
    Get-ChildItem 'D:\Java' -Directory -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match "(jdk|zulu)[-_]?$v(\D|$)" -and (Test-Path "$($_.FullName)\bin\javac.exe") } |
        Sort-Object { [regex]::Replace($_.Name, '\d+', { $args[0].Value.PadLeft(6, '0') }) } -Descending |
        Select-Object -First 1 -ExpandProperty FullName
}

# Drop other JDK entries from a PATH string and put the chosen one first
function Update-PathString([string]$path, [string]$bin) {
    $keep = $path -split ';' | Where-Object {
        if (-not $_) { return $false }
        $dir = [Environment]::ExpandEnvironmentVariables($_)
        if ($dir -like "$env:SystemRoot*") { return $true }   # never remove Windows folders
        -not ($dir -match 'javapath|%JAVA_HOME%' -or [IO.File]::Exists("$dir\javac.exe"))
    }
    (@($bin) + $keep) -join ';'
}

$jdk = Find-Jdk $Version
if (-not $jdk -or -not (Test-Path "$jdk\bin\java.exe")) {
    throw "JDK $Version not found. Add its folder to `$Overrides in this script."
}

if ($Scope -ne 'Session') {
    $key = if ($Scope -eq 'User') { 'HKCU:\Environment' }
           else { 'HKLM:\SYSTEM\CurrentControlSet\Control\Session Manager\Environment' }
    # Read the raw value so entries like %SystemRoot% are preserved
    $raw = (Get-Item $key).GetValue('Path', '', 'DoNotExpandEnvironmentNames')
    Set-ItemProperty $key -Name Path -Value (Update-PathString $raw "$jdk\bin") -Type ExpandString
    # Setting this also notifies Windows that the environment changed
    [Environment]::SetEnvironmentVariable('JAVA_HOME', $jdk, $Scope)
}

$env:JAVA_HOME = $jdk
$env:Path = Update-PathString $env:Path "$jdk\bin"

Write-Host "JAVA_HOME = $jdk ($Scope)" -ForegroundColor Green
& "$jdk\bin\java.exe" -version

if ($Scope -eq 'User') {
    $machine = [Environment]::GetEnvironmentVariable('Path', 'Machine') -split ';'
    if ($machine | Where-Object { $_ -and ($_ -match 'javapath' -or [IO.File]::Exists("$_\java.exe")) }) {
        Write-Warning 'The system PATH also has a Java entry, which wins in new windows. Run with -Scope Machine as Administrator.'
    }
}