# Install the Cloudreve CLI (cloudreve-cli.exe and cr.exe) from a GitHub release.
#
#   irm https://raw.githubusercontent.com/Dvorinka/cloudreve/master/cli/install.ps1 | iex
#
# Configure through environment variables (set them before running the line above):
#   $env:CLOUDREVE_CLI_VERSION      release to install, X.Y.Z (default: newest cli-v*)
#   $env:CLOUDREVE_CLI_INSTALL_DIR  target directory (default: %LOCALAPPDATA%\Programs\cloudreve-cli)
#   $env:CLOUDREVE_CLI_FORCE=1      replace a cr.exe that is not the Cloudreve CLI
#   $env:CLOUDREVE_CLI_UNINSTALL=1  remove the binaries and the PATH entry (config is kept)
#   $env:CLOUDREVE_CLI_BASE_URL     alternate release mirror (testing)
#
# The archive is verified against its published SHA-256 before anything is installed.
# Works on Windows PowerShell 5.1 and PowerShell 7+.

function Install-CloudreveCli {
  $ErrorActionPreference = 'Stop'
  $ProgressPreference = 'SilentlyContinue' # progress rendering makes 5.1 downloads very slow

  $repo = 'Dvorinka/cloudreve'
  $baseUrl = if ($env:CLOUDREVE_CLI_BASE_URL) { $env:CLOUDREVE_CLI_BASE_URL.TrimEnd('/') } else { "https://github.com/$repo/releases/download" }
  $apiUrl = "https://api.github.com/repos/$repo/releases"

  if ($PSVersionTable.PSVersion.Major -ge 6 -and -not $IsWindows) {
    throw 'This installer is for Windows. On Linux and macOS use install.sh.'
  }
  if ($PSVersionTable.PSVersion.Major -lt 6) {
    [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
  }

  $dir = $env:CLOUDREVE_CLI_INSTALL_DIR
  if (-not $dir) { $dir = Join-Path $env:LOCALAPPDATA 'Programs\cloudreve-cli' }
  $dir = [IO.Path]::GetFullPath($dir)

  function Get-FileSha256([string]$Path) { (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant() }

  # True when $A is a byte-identical copy of $B (a previous install of ours).
  function Test-SameFile([string]$A, [string]$B) {
    (Test-Path -LiteralPath $A -PathType Leaf) -and (Test-Path -LiteralPath $B -PathType Leaf) -and ((Get-FileSha256 $A) -eq (Get-FileSha256 $B))
  }

  # A running executable cannot be overwritten, but it can be renamed out of the way.
  function Install-File([string]$Source, [string]$Destination) {
    if (Test-Path -LiteralPath $Destination) {
      $old = "$Destination.old"
      Remove-Item -LiteralPath $old -Force -ErrorAction SilentlyContinue
      Move-Item -LiteralPath $Destination -Destination $old -Force
    }
    Copy-Item -LiteralPath $Source -Destination $Destination -Force
    Remove-Item -LiteralPath "$Destination.old" -Force -ErrorAction SilentlyContinue
  }

  function Remove-PathEntry([string]$Entry) {
    $current = [Environment]::GetEnvironmentVariable('Path', 'User')
    if (-not $current) { return }
    $kept = @($current -split ';' | Where-Object { $_ -and ($_.TrimEnd('\') -ne $Entry.TrimEnd('\')) })
    [Environment]::SetEnvironmentVariable('Path', ($kept -join ';'), 'User')
  }

  if ($env:CLOUDREVE_CLI_UNINSTALL -eq '1') {
    $cli = Join-Path $dir 'cloudreve-cli.exe'
    $cr = Join-Path $dir 'cr.exe'
    if (-not (Test-Path -LiteralPath $cli)) { Write-Host "Nothing to remove in $dir"; return }
    if (Test-SameFile $cr $cli) { Remove-Item -LiteralPath $cr -Force }
    Remove-Item -LiteralPath $cli -Force
    Remove-PathEntry $dir
    if (-not (Get-ChildItem -LiteralPath $dir -Force)) { Remove-Item -LiteralPath $dir -Force }
    Write-Host "Removed cloudreve-cli from $dir"
    Write-Host 'Accounts and credentials in %USERPROFILE%\.config\cloudreve were left in place.'
    return
  }

  $arch = if ($env:PROCESSOR_ARCHITEW6432) { $env:PROCESSOR_ARCHITEW6432 } else { $env:PROCESSOR_ARCHITECTURE }
  switch ($arch) {
    'AMD64' { }
    'ARM64' { Write-Warning 'No native arm64 build is published; using the x64 build under Windows emulation.' }
    default { throw "Unsupported architecture '$arch'." }
  }

  $tar = Join-Path $env:SystemRoot 'System32\tar.exe'
  if (-not (Test-Path -LiteralPath $tar)) { throw 'tar.exe was not found (it ships with Windows 10 1803 and later).' }

  $version = $env:CLOUDREVE_CLI_VERSION
  if ($version) { $version = $version -replace '^cli-v', '' }

  if (-not $version) {
    # The repo also publishes server/desktop/android releases, so /releases/latest cannot be used.
    for ($page = 1; $page -le 5 -and -not $version; $page++) {
      $releases = @(Invoke-RestMethod -Uri "${apiUrl}?per_page=100&page=$page" -Headers @{ 'User-Agent' = 'cloudreve-cli-installer' })
      if ($releases.Count -eq 0) { break }
      $hit = $releases | Where-Object { $_.tag_name -match '^cli-v(\d+\.\d+\.\d+)$' } | Select-Object -First 1
      if ($hit) { $version = $hit.tag_name -replace '^cli-v', '' }
    }
    if (-not $version) { throw "No cli-v* release found for $repo." }
  }
  if ($version -notmatch '^\d+\.\d+\.\d+$') { throw "Invalid version '$version' (expected X.Y.Z)." }

  $tag = "cli-v$version"
  $asset = "cloudreve-cli-$version-windows-x64.tar.gz"
  Write-Host "Installing Cloudreve CLI $version (windows-x64)"

  $work = Join-Path ([IO.Path]::GetTempPath()) ('cloudreve-cli-' + [Guid]::NewGuid().ToString('N'))
  New-Item -ItemType Directory -Path $work | Out-Null
  try {
    $archive = Join-Path $work $asset
    try {
      Invoke-WebRequest -Uri "$baseUrl/$tag/$asset" -OutFile $archive -UseBasicParsing
      Invoke-WebRequest -Uri "$baseUrl/$tag/$asset.sha256" -OutFile "$archive.sha256" -UseBasicParsing
    } catch {
      throw "Could not download $asset from release $tag ($($_.Exception.Message))."
    }

    $want = ((Get-Content -LiteralPath "$archive.sha256" -TotalCount 1) -split '\s+')[0].ToLowerInvariant()
    if ($want -notmatch '^[0-9a-f]{64}$') { throw "Malformed checksum file for $asset." }
    $got = Get-FileSha256 $archive
    if ($got -ne $want) { throw "Checksum mismatch for $asset (expected $want, got $got)." }

    $extracted = Join-Path $work 'x'
    New-Item -ItemType Directory -Path $extracted | Out-Null
    & $tar -xzf $archive -C $extracted
    if ($LASTEXITCODE -ne 0) { throw "Could not extract $asset." }
    foreach ($name in 'cloudreve-cli.exe', 'cr.exe') {
      if (-not (Test-Path -LiteralPath (Join-Path $extracted $name))) { throw 'Archive is missing the expected binaries.' }
    }

    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    $cliPath = Join-Path $dir 'cloudreve-cli.exe'
    $crPath = Join-Path $dir 'cr.exe'

    # cr is also the CodeRabbit CLI alias; never replace a binary that is not ours.
    $installCr = (-not (Test-Path -LiteralPath $crPath)) -or (Test-SameFile $crPath $cliPath) -or ($env:CLOUDREVE_CLI_FORCE -eq '1')

    Install-File (Join-Path $extracted 'cloudreve-cli.exe') $cliPath
    if ($installCr) {
      Install-File (Join-Path $extracted 'cr.exe') $crPath
    } else {
      Write-Warning "$crPath already exists and is not the Cloudreve CLI; left untouched (use cloudreve-cli, or set CLOUDREVE_CLI_FORCE=1)."
    }
  } finally {
    Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
  }

  $reported = (& $cliPath --version) -join ''
  if ($reported -ne "cr $version") { throw "Installed binary reports '$reported', expected 'cr $version'." }
  Write-Host "Installed cloudreve-cli $version to $dir"

  $userPath = [Environment]::GetEnvironmentVariable('Path', 'User')
  $onPath = @($userPath -split ';' | Where-Object { $_.TrimEnd('\') -eq $dir.TrimEnd('\') }).Count -gt 0
  if (-not $onPath) {
    $newPath = if ($userPath) { $userPath.TrimEnd(';') + ';' + $dir } else { $dir }
    [Environment]::SetEnvironmentVariable('Path', $newPath, 'User')
    Write-Host "Added $dir to your user PATH. Open a new terminal to pick it up."
  }
  $env:Path = "$env:Path;$dir"

  Write-Host 'Next:  cloudreve-cli auth login --server https://your-cloudreve.example'
}

Install-CloudreveCli
