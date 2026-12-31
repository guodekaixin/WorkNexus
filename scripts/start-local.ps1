param(
  [ValidateSet("jar", "source")]
  [string]$Mode = "jar",
  [int]$Port = 18090,
  [switch]$Rebuild
)

$ErrorActionPreference = "Stop"
$repo = Split-Path -Parent $PSScriptRoot
Set-Location $repo

$env:JAVA_HOME = "C:\Program Files\Java\jdk-25.0.5.0.2"
$env:STORAGE_PROVIDER = "minio"
$env:OCR_PROVIDER = "http"
$env:OCR_ENDPOINT = "http://localhost:8866"

if (-not $env:AUTH_ENABLED) { $env:AUTH_ENABLED = "true" }
if (-not $env:AUTH_SECRET) {
  $env:AUTH_SECRET = [guid]::NewGuid().ToString("N") + [guid]::NewGuid().ToString("N")
}
if (-not $env:AUTH_BOOTSTRAP_PASSWORD) {
  $env:AUTH_BOOTSTRAP_PASSWORD = [guid]::NewGuid().ToString("N").Substring(0, 16)
}

$java = Join-Path $env:JAVA_HOME "bin\java.exe"
$mvn = "C:\Program Files\Java\apache-maven-3.9.16\bin\mvn.cmd"
$jar = Join-Path $repo "worknexus-api\target\worknexus-api-0.1.0-SNAPSHOT.jar"

Write-Host "Repo: $repo"
Write-Host "Mode: $Mode  Port: $Port"
Write-Host "Make sure Docker Desktop is running and containers worknexus-mysql-1, worknexus-minio-1, worknexus-ocr-1 are up."

if ($Mode -eq "source") {
  Write-Host "[1/2] Install modules to local repo..."
  & $mvn -B -pl worknexus-api -am install -DskipTests
  if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
  Write-Host "[2/2] spring-boot:run on port $Port ..."
  & $mvn -f "worknexus-api\pom.xml" spring-boot:run "-Dspring-boot.run.arguments=--server.port=$Port"
  exit $LASTEXITCODE
}

if ($Rebuild -or -not (Test-Path $jar)) {
  Write-Host "[1/2] Package fat jar..."
  & $mvn -B -pl worknexus-api -am package -DskipTests
  if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
Write-Host "[2/2] java -jar on port $Port ..."
& $java -jar $jar "--server.port=$Port"
exit $LASTEXITCODE
