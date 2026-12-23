param(
    [switch] $CompileOnly,
    [switch] $SmokeTest,
    [ValidateRange(1, 10)]
    [int] $Repeat = 1
)

$ErrorActionPreference = "Stop"
$projectRoot = $PSScriptRoot
$sourceRoot = Join-Path $projectRoot "src/main/java"
$classesDir = Join-Path $projectRoot ".build/classes"

if (-not (Get-Command javac -ErrorAction SilentlyContinue)) {
    throw "Khong tim thay javac. Cai JDK 11+ va them thu muc bin cua JDK vao PATH."
}
if (-not (Get-Command java -ErrorAction SilentlyContinue)) {
    throw "Khong tim thay java. Cai JDK 11+ va them thu muc bin cua JDK vao PATH."
}

$sources = @(Get-ChildItem -LiteralPath $sourceRoot -Filter "*.java" -File -Recurse |
    ForEach-Object { $_.FullName })
if ($sources.Count -eq 0) {
    throw "Khong tim thay file Java trong $sourceRoot."
}

New-Item -ItemType Directory -Path $classesDir -Force | Out-Null
& javac --release 11 -encoding UTF-8 -d $classesDir @sources
if ($LASTEXITCODE -ne 0) {
    throw "javac loi (exit code $LASTEXITCODE)."
}
Write-Host "Da bien dich $($sources.Count) file Java vao $classesDir"

if ($SmokeTest) {
    $testRoot = Join-Path $projectRoot "src/test/java"
    $testClassesDir = Join-Path $projectRoot ".build/test-classes"
    $tests = @(Get-ChildItem -LiteralPath $testRoot -Filter "*.java" -File -Recurse -ErrorAction SilentlyContinue |
        ForEach-Object { $_.FullName })
    if ($tests.Count -eq 0) {
        throw "Khong tim thay test Java trong $testRoot."
    }
    New-Item -ItemType Directory -Path $testClassesDir -Force | Out-Null
    & javac --release 11 -encoding UTF-8 -cp $classesDir -d $testClassesDir @tests
    if ($LASTEXITCODE -ne 0) {
        throw "javac loi khi bien dich test (exit code $LASTEXITCODE)."
    }
    $classpath = "$classesDir;$testClassesDir"
    & java -cp $classpath bt03tcpnhom02.TransferSmokeTest "--repeat=$Repeat"
    if ($LASTEXITCODE -ne 0) {
        throw "Transport smoke test loi (exit code $LASTEXITCODE)."
    }
} elseif (-not $CompileOnly) {
    & java -cp $classesDir bt03tcpnhom02.Main
    if ($LASTEXITCODE -ne 0) {
        throw "Ung dung loi (exit code $LASTEXITCODE)."
    }
}
