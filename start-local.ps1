$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

if (Test-Path '.local-exam.json') {
    $settings = Get-Content '.local-exam.json' -Raw | ConvertFrom-Json
    if (!$env:EXAM_DB_PASSWORD) { $env:EXAM_DB_PASSWORD = $settings.dbPassword }
    if (!$env:EXAM_FIRST_TEACHER) { $env:EXAM_FIRST_TEACHER = $settings.teacher }
    if (!$env:EXAM_FIRST_PASSWORD) { $env:EXAM_FIRST_PASSWORD = $settings.teacherPassword }
}

$jar = Join-Path $PSScriptRoot 'backend/target/exam-system-1.0.0.jar'
$vite = Join-Path $PSScriptRoot 'frontend/node_modules/vite/bin/vite.js'
if (!(Test-Path $jar)) {
    & mvn.cmd -f backend/pom.xml package
    if ($LASTEXITCODE -ne 0) { throw 'Backend build failed.' }
}
if (!(Test-Path $vite)) {
    Push-Location frontend
    try {
        & npm.cmd ci
        if ($LASTEXITCODE -ne 0) { throw 'Frontend dependency installation failed.' }
    } finally {
        Pop-Location
    }
}
$backend = $null
$frontend = $null
try {
    $backend = Start-Process java -ArgumentList '-jar', ('"' + $jar + '"') -WorkingDirectory $PSScriptRoot -WindowStyle Hidden -PassThru -RedirectStandardOutput 'backend/target/local.out' -RedirectStandardError 'backend/target/local.err'
    $frontend = Start-Process node -ArgumentList ('"' + $vite + '"') -WorkingDirectory (Join-Path $PSScriptRoot 'frontend') -WindowStyle Hidden -PassThru -RedirectStandardOutput 'backend/target/frontend.out' -RedirectStandardError 'backend/target/frontend.err'
    Write-Host 'http://127.0.0.1:5174'
    while (!$backend.HasExited -and !$frontend.HasExited) {
        Start-Sleep -Seconds 1
    }
    throw 'A service stopped. Check backend/target/local.out and backend/target/frontend.err.'
} finally {
    foreach ($service in @($backend, $frontend)) {
        if ($service -and !$service.HasExited) { Stop-Process -Id $service.Id }
    }
}
