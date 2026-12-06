$ErrorActionPreference = 'Stop'

Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    wsl.exe -d Ubuntu -- bash scripts/start-local-vector-db.sh
    if ($LASTEXITCODE -ne 0) {
        throw 'TestPilot PostgreSQL did not start.'
    }

    $databasePassword = wsl.exe -d Ubuntu -- sh -lc 'cd && cat .local/share/testpilot-pg/app-password'
    if ($LASTEXITCODE -ne 0 -or $databasePassword -notmatch '^[0-9a-f]{48}$') {
        throw 'Could not load the local database password.'
    }
    $env:TESTPILOT_RAG_ENABLED = 'true'
    $env:TESTPILOT_RAG_JDBC_URL = 'jdbc:postgresql://127.0.0.1:15432/testpilot'
    $env:TESTPILOT_RAG_DB_USER = 'testpilot'
    $env:TESTPILOT_RAG_DB_PASSWORD = $databasePassword

    if (-not $env:AI_DASHSCOPE_API_KEY) {
        throw 'Set AI_DASHSCOPE_API_KEY in this terminal before starting the backend.'
    }
    mvn.cmd spring-boot:run
    if ($LASTEXITCODE -ne 0) {
        throw 'TestPilot backend did not start.'
    }
} finally {
    Remove-Item Env:TESTPILOT_RAG_DB_PASSWORD -ErrorAction SilentlyContinue
    Pop-Location
}
