# Check environment script - verifies java and maven versions
Write-Output "Java version:"
java -version 2>&1

Write-Output "Maven version:"
mvn -version 2>&1

# Tell user if JDK is 21 or not
$javaVersionOutput = java -version 2>&1 | Out-String
if ($javaVersionOutput -match '"21') {
    Write-Output "Good: Java 21 detected."
} else {
    Write-Output "Warning: Java 21 not detected. Some project features require Java 21. Please run scripts/setup-java-21.ps1 to install"
}
