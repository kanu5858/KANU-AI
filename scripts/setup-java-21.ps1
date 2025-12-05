# Setup Java 21 on Windows (PowerShell)
# This script tries to install Temurin 21 via winget if available, and provides guidance if not.

Write-Output "Checking existing Java version..."
$javaVersion = & java -version 2>&1 | Select-String 'version' -SimpleMatch
Write-Output $javaVersion

if ($javaVersion -match '"21') {
    Write-Output "Java 21 is already installed."
    exit 0
}

# Try winget first (Windows 10/11)
if (Get-Command winget -ErrorAction SilentlyContinue) {
    Write-Output "Installing Eclipse Temurin 21 JDK via winget..."
    Write-Output "You may be prompted for elevation/confirmation."
    winget install --id EclipseAdoptium.Temurin.21.JDK -e --accept-package-agreements --accept-source-agreements
    if ($LASTEXITCODE -ne 0) {
        Write-Output "winget installation failed or was cancelled. Please install JDK 21 manually from https://adoptium.net or https://jdk.java.net/21/"
        exit 1
    } else {
        Write-Output "Installed Temurin 21. You may need to open a new terminal session.
Run: java -version"
        exit 0
    }
}

# Fallback: instruct manual download
Write-Output "winget not found. Please download and install a JDK 21 from: https://adoptium.net or https://jdk.java.net/21/"
Write-Output "After installation, set JAVA_HOME environment variable and add its bin to PATH. E.g. (PowerShell admin):"
Write-Output "  [Environment]::SetEnvironmentVariable('JAVA_HOME','C:\\Program Files\\Eclipse Adoptium\\jdk-21.0.2.10-hotspot','Machine')"
Write-Output "  $env:Path = 'C:\\Program Files\\Eclipse Adoptium\\jdk-21.0.2.10-hotspot\\bin;' + $env:Path"
Write-Output "Open a new terminal and run: java -version"
