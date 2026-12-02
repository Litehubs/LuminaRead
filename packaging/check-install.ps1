# This script installs the package on a disposable CI runner.
param(
    [string] $PreviousInstaller,
    [ValidatePattern('^[0-9]+\.[0-9]+\.[0-9]+$')][string] $PreviousVersion
)

$ErrorActionPreference = 'Stop'

function Invoke-CheckedProcess($path, $description, $timeoutMillis, $arguments) {
    $parameters = @{ FilePath = $path; PassThru = $true }
    if ($arguments) { $parameters.ArgumentList = $arguments }
    $process = Start-Process @parameters
    if (!$process) { throw "$description did not start a process" }
    try {
        if (!$process.WaitForExit($timeoutMillis)) {
            $process.Kill()
            throw "$description timed out"
        }
        if ($process.ExitCode -ne 0) { throw "$description exited with code $($process.ExitCode)" }
    } finally {
        $process.Dispose()
    }
}

function Invoke-InstalledLauncher($launcher, $profileDir) {
    $oldJavaOptions = $env:JAVA_TOOL_OPTIONS
    try {
        $env:JAVA_TOOL_OPTIONS = "-Djava.awt.headless=true `"-Duser.home=$profileDir`""
        Invoke-CheckedProcess $launcher 'Installed launcher' 30000
    } finally {
        $env:JAVA_TOOL_OPTIONS = $oldJavaOptions
    }
}

function Get-WindowsInstallations {
    $registryPaths = @(
        'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*',
        'HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*',
        'HKLM:\Software\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*'
    )
    Get-ItemProperty -Path $registryPaths -ErrorAction SilentlyContinue |
        Where-Object { $_.DisplayName -eq 'LuminaRead' }
}

function Get-WindowsInstallation($expectedVersion) {
    $entries = @(Get-WindowsInstallations)
    if ($entries.Count -ne 1) { throw "Expected one registered LuminaRead installation, found $($entries.Count)" }
    $entry = $entries[0]
    if ($entry.DisplayVersion -ne $expectedVersion) {
        throw "Expected registered version $expectedVersion, found $($entry.DisplayVersion)"
    }

    $installDir = Join-Path $env:LOCALAPPDATA 'LuminaRead'
    $launcher = Join-Path $installDir 'LuminaRead.exe'
    $java = Join-Path $installDir 'runtime/bin/java.exe'
    $jar = Join-Path $installDir 'app/LuminaRead.jar'
    foreach ($installedFile in @($launcher, $java, $jar)) {
        if (!(Test-Path -LiteralPath $installedFile -PathType Leaf)) { throw "Missing installed file $installedFile" }
    }

    $userPrograms = [Environment]::GetFolderPath([Environment+SpecialFolder]::Programs)
    $commonPrograms = [Environment]::GetFolderPath([Environment+SpecialFolder]::CommonPrograms)
    $shortcuts = @(Get-ChildItem -LiteralPath $userPrograms, $commonPrograms -File -Recurse -Filter 'LuminaRead.lnk')
    if ($shortcuts.Count -ne 1) {
        throw "Expected one LuminaRead Start menu shortcut, found $($shortcuts.Count)"
    }
    $userShortcut = $shortcuts[0].FullName
    if (!$userShortcut.StartsWith("$userPrograms\", [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Expected one LuminaRead Start menu shortcut in the current user Start menu'
    }
    $shortcut = (New-Object -ComObject WScript.Shell).CreateShortcut($userShortcut)
    if ($shortcut.TargetPath -ne $launcher -or $shortcut.Arguments) {
        throw "The Start menu shortcut does not launch the registered LuminaRead executable at $launcher"
    }

    [pscustomobject] @{
        Directory = $installDir
        ProductCode = $entry.PSChildName
        Shortcut = $userShortcut
        Java = $java
        Jar = $jar
    }
}

function Invoke-ProfileCheck($installation, $profileDir, $mode) {
    $classpath = "$root/target/test-classes$([IO.Path]::PathSeparator)$($installation.Jar)"
    & $installation.Java "-Duser.home=$profileDir" '-Djava.awt.headless=true' -cp $classpath com.luminaread.InstallProfile $mode
    if ($LASTEXITCODE -ne 0) { throw "Windows installation profile check failed in mode $mode" }
}

if (($PreviousInstaller -or $PreviousVersion) -and (!$IsWindows -or !$PreviousInstaller -or !$PreviousVersion)) {
    throw 'Specify both PreviousInstaller and PreviousVersion for a Windows upgrade check'
}

$root = Split-Path -Parent $PSScriptRoot
$profileDir = Join-Path ([IO.Path]::GetTempPath()) ("luminaread-install-" + [Guid]::NewGuid())
New-Item -ItemType Directory $profileDir | Out-Null
try {
    if ($IsWindows) {
        $packages = @(Get-ChildItem -LiteralPath "$root/target/packaging/installers" -File -Filter '*.exe')
        if ($packages.Count -ne 1) { throw 'Expected exactly one current Windows installer' }
        [xml] $pom = Get-Content -LiteralPath "$root/pom.xml" -Raw
        $currentVersion = [string] $pom.project.version -replace '-SNAPSHOT$'
        $installerArguments = '/quiet', '/norestart'
        if ($PreviousInstaller) {
            if ([version] $PreviousVersion -ge [version] $currentVersion) {
                throw "The previous Windows installer version must be older than $currentVersion"
            }
            $baseline = Get-Item -LiteralPath $PreviousInstaller
            if (@(Get-WindowsInstallations).Count -ne 0) { throw 'An upgrade check requires a clean Windows runner' }
            Invoke-CheckedProcess $baseline.FullName "Windows installer $PreviousVersion" 120000 $installerArguments
            $previous = Get-WindowsInstallation $PreviousVersion
            Invoke-InstalledLauncher $previous.Shortcut $profileDir
            Invoke-ProfileCheck $previous $profileDir 'seed'
            Remove-Item -LiteralPath (Join-Path $profileDir '.luminaread/library.lock')
        }

        Invoke-CheckedProcess $packages[0].FullName "Windows installer $currentVersion" 120000 $installerArguments
        $installation = Get-WindowsInstallation $currentVersion
        if ($PreviousInstaller -and ($installation.ProductCode -eq $previous.ProductCode -or
            $installation.Directory -ne $previous.Directory -or $installation.Shortcut -ne $previous.Shortcut)) {
            throw 'The upgrade did not replace the registered product in the existing installation'
        }
        if ((Get-FileHash -LiteralPath $installation.Jar).Hash -ne (Get-FileHash -LiteralPath "$root/target/LuminaRead.jar").Hash) {
            throw 'The installed JAR differs from the current build'
        }
        $launcher = $installation.Shortcut
        $java = $installation.Java
        $jar = $installation.Jar
    } elseif ($IsLinux) {
        $package = Get-Item "$root/target/packaging/installers/*.deb"
        & sudo apt-get install -y $package.FullName
        if ($LASTEXITCODE -ne 0) { throw 'Debian package installation failed' }
        $installedFiles = dpkg -L luminaread
        $launcher = $installedFiles | Where-Object { $_ -cmatch '/bin/LuminaRead$' }
        $java = $installedFiles | Where-Object { $_ -cmatch '/runtime/bin/java$' }
        $jar = $installedFiles | Where-Object { $_ -cmatch '/app/LuminaRead\.jar$' }
        $desktopEntry = Get-ChildItem /usr/share/applications -Filter '*.desktop' |
            Where-Object { $_.Name -match 'luminaread' }
        if (!$desktopEntry) { throw 'The package did not register a desktop launcher' }
    } else {
        throw 'Unsupported installation test platform'
    }

    Invoke-InstalledLauncher $launcher $profileDir
    if ($PreviousInstaller) {
        if (!(Test-Path -LiteralPath (Join-Path $profileDir '.luminaread/library.lock') -PathType Leaf)) {
            throw 'The upgraded launcher did not open the isolated profile'
        }
        Invoke-ProfileCheck $installation $profileDir 'verify'
    }
    if (!(Get-ChildItem (Join-Path $profileDir 'LuminaRead_Books') -Filter '*.fb2')) {
        throw 'The installed launcher did not initialize the library'
    }

    $classpath = "$root/target/test-classes$([IO.Path]::PathSeparator)$jar"
    # Exercise the installed Java runtime and PDF worker, without any system Java or Poppler.
    & $java "-Duser.home=$profileDir" '-Djava.awt.headless=true' '-Dluminaread.debugPdf=true' -cp $classpath com.luminaread.RegressionSmokeTest
    if ($LASTEXITCODE -ne 0) { throw 'The installed runtime failed the reading and PDF smoke test' }
} finally {
    Remove-Item -LiteralPath $profileDir -Recurse -Force
}
