# One-click local launcher for Twiggy Genie (Spring Boot 4 + Live Cloud Firestore asia-south1)
$ErrorActionPreference = "Stop"

# Load .env into process environment
$envFile = "S:\AccioJob\.env"
if (Test-Path $envFile) {
    Get-Content $envFile | ForEach-Object {
        $line = $_.Trim()
        if ($line -and -not $line.StartsWith("#") -and $line.Contains("=")) {
            $idx = $line.IndexOf("=")
            $k = $line.Substring(0, $idx).Trim()
            $v = $line.Substring($idx + 1).Trim()
            [System.Environment]::SetEnvironmentVariable($k, $v, "Process")
        }
    }
}

$jdk21 = Get-ChildItem "C:\Program Files\Microsoft\jdk-21*" -Directory -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty FullName
if (-not $jdk21) { throw "JDK 21 not found under C:\Program Files\Microsoft\jdk-21*" }
$env:JAVA_HOME = $jdk21
$env:Path = "$jdk21\bin;S:\tools\maven\apache-maven-3.9.9\bin;" + $env:Path

Write-Host "Starting Twiggy Genie on http://localhost:$($env:PORT) (Firestore project: $($env:FIREBASE_PROJECT_ID))..." -ForegroundColor Cyan
Set-Location "S:\AccioJob\backend"
mvn "-Dmaven.repo.local=S:\DevCache\m2" spring-boot:run
