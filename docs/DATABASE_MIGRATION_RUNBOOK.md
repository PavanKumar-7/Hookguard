# HookGuard Database Migration & Recovery Runbook

## 1. Migration Overview

| Version | File | Purpose | Notes |
|---|---|---|---|
| `V1` | `V1__initial_core_schema.sql` | Core `webhook_endpoints`, `webhook_events`, `delivery_attempts` | Baseline target for legacy production DBs lacking `flyway_schema_history` |
| `V2` | `V2__create_users_and_organizations.sql` | `app_users`, `organizations`, `organization_members` | Restrictive `NO ACTION` foreign keys |
| `V3` | `V3__assign_endpoints_to_organization.sql` | Adds `webhook_endpoints.organization_id`, assigns legacy endpoints to `Default Organization` | Non-idempotent `ALTER TABLE` / constraint addition |
| `V4` | `V4__widen_signing_secret_for_encryption.sql` | Widens `webhook_endpoints.signing_secret` from `VARCHAR(100)` to `VARCHAR(512)` | Safe metadata/type widening in PostgreSQL; preserves existing `whsec_...` rows |
| `V5` | `V5__create_organization_invitations.sql` | Creates `organization_invitations` with `token_hash` unique index & restrictive FKs | Forward-only additive table |

All runtime deployments must keep `spring.jpa.hibernate.ddl-auto=validate`.

---

## 2. Legacy Baseline & Direct vs. Pooled Connection Separation

1. **Always separate Flyway from the pooled runtime datasource:**
   - Runtime (`HOOKGUARD_DB_URL`): Neon **pooled** (`-pooler.`) endpoint with `sslmode=verify-full` (or platform-appropriate SSL verification).
   - Flyway (`SPRING_FLYWAY_URL`, `SPRING_FLYWAY_USER`, `SPRING_FLYWAY_PASSWORD`): Neon **direct** (non-`-pooler.`) endpoint so PostgreSQL advisory locks and transactional DDL execute cleanly outside PgBouncer transaction pooling.
2. **Existing production DBs that already applied `V1` + `V2`:**
   - Do **not** change `application.properties` (`spring.flyway.baseline-on-migrate=false`).
   - Run Flyway over `SPRING_FLYWAY_URL` (direct endpoint); Flyway will detect `V1` + `V2` in `flyway_schema_history` and apply `V3`, `V4`, `V5`.
3. **Unbaselined legacy DBs (with `V1` tables only and no `flyway_schema_history`):**
   - Temporarily pass session-only overrides:
     `SPRING_FLYWAY_BASELINE_ON_MIGRATE=true`, `SPRING_FLYWAY_BASELINE_VERSION=1`, `SPRING_FLYWAY_BASELINE_DESCRIPTION="Existing HookGuard core schema"`, and `SPRING_FLYWAY_URL=<direct-url>`.

---

## 3. Rehearsing `V1`–`V5` and Secret Encryption in Two Separate Stages

Never combine schema migrations (`V1`–`V5`) and in-place plaintext secret encryption into a single uncontrolled rollout. Rehearse them sequentially as **Stage A** and **Stage B** on a fresh Neon backup branch cloned from current production.

### Mandatory Host Safety Rules Before Any Rehearsal
- Explicitly verify in **Neon Console** that the selected branch is your isolated backup branch cloned from production. A user-supplied hostname match validates consistency between direct and pooled inputs only—it is **not** independent proof of Neon branch identity.
- Explicitly **reject** both known development Neon hosts regardless of which URL field is checked:
  - Direct dev host: `ep-falling-tree-biovm80t.c-5.ap-southeast-1.aws.neon.tech`
  - Pooled dev host: `ep-falling-tree-biovm80t-pooler.c-5.ap-southeast-1.aws.neon.tech`
- Explicitly **reject** your production Neon hostnames (both direct and `-pooler.`) and any `hookguard-dev` hostname.
- Never echo, log, or print credentials, encryption keys, or full JDBC URLs. Keep all environment overrides strictly session-only (`Process` scope).

### Stage A: `V1`–`V5` Flyway Migration and Hibernate `ddl-auto=validate`

1. Create a fresh Neon backup branch from current production.
2. Execute the **Pre-Migration Read-Only SQL Checks** (Section 5) against the backup branch and record baseline row counts.
3. Run the **Stage A PowerShell 5.1 Rehearsal Script** below locally on port `8081` (`HOOKGUARD_SECRET_MIGRATE_PLAINTEXT_ON_STARTUP=false`, `HOOKGUARD_SECRET_ALLOW_PLAINTEXT_READ=true`, `HOOKGUARD_SCHEDULER_ENABLED=false`). Both `java -version` and `mvn -version` are verified for Java 21 before building with `mvn` (no Maven wrapper exists). All relevant `Process`-scope variables (`SPRING_*`, `HOOKGUARD_*`, `SERVER_PORT`, `JAVA_TOOL_OPTIONS`, `_JAVA_OPTIONS`, including `SPRING_CONFIG_*` and `SPRING_APPLICATION_JSON`) are dynamically snapshot-captured, cleared, and restored in `finally`.
   - If the backup DB represents an unbaselined legacy `V1` schema without `flyway_schema_history`, answer `YES` when prompted so session-only `SPRING_FLYWAY_BASELINE_ON_MIGRATE=true`, `SPRING_FLYWAY_BASELINE_VERSION=1`, and `SPRING_FLYWAY_BASELINE_DESCRIPTION="Existing HookGuard core schema"` are set.
4. Wait for startup logs confirming Flyway execution and Hibernate `ddl-auto=validate` completion, verify `GET http://127.0.0.1:8081/api/health` returns `UP`, then stop the local process cleanly (`Ctrl+C`). **Do not treat startup logs, `Ctrl+C`, or process exit alone as proof of successful migration.**
5. Run the **Post-Migration Read-Only SQL Checks** (Section 5) and require: Flyway versions `1`–`5` all `success = true`, all legacy counts preserved, and `0` endpoints missing a valid organization.

```powershell
# STAGE A REHEARSAL (V1-V5 Schema Migration + ddl-auto=validate; NO secret migration)
$ErrorActionPreference = "Stop"

$HookGuardEnvPattern = '^(SPRING_|HOOKGUARD_|SERVER_PORT$|JAVA_TOOL_OPTIONS$|_JAVA_OPTIONS$)'

function Save-HookGuardProcessEnv {
    $snapshot = @{}
    $processVars = [Environment]::GetEnvironmentVariables("Process")
    foreach ($key in $processVars.Keys) {
        $name = [string]$key
        if ($name -match $HookGuardEnvPattern) {
            $snapshot[$name] = [string]$processVars[$key]
        }
    }
    foreach ($name in @($snapshot.Keys)) {
        [Environment]::SetEnvironmentVariable($name, $null, "Process")
    }
    return $snapshot
}

function Restore-HookGuardProcessEnv {
    param([hashtable]$Snapshot)
    if ($null -eq $Snapshot) {
        return
    }
    $currentVars = [Environment]::GetEnvironmentVariables("Process")
    foreach ($key in @($currentVars.Keys)) {
        $name = [string]$key
        if ($name -match $HookGuardEnvPattern -and -not $Snapshot.ContainsKey($name)) {
            [Environment]::SetEnvironmentVariable($name, $null, "Process")
        }
    }
    foreach ($entry in $Snapshot.GetEnumerator()) {
        [Environment]::SetEnvironmentVariable($entry.Key, $entry.Value, "Process")
    }
}

function Read-PlainFromSecureString {
    param([Parameter(Mandatory = $true)][Security.SecureString]$SecureValue)
    $bstr = [System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($SecureValue)
    try {
        return [System.Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
    } finally {
        if ($bstr -ne [IntPtr]::Zero) {
            [System.Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
        }
    }
}

function Parse-PostgresJdbcUri {
    param(
        [Parameter(Mandatory = $true)][string]$JdbcUrl,
        [Parameter(Mandatory = $true)][string]$Label
    )
    if ([string]::IsNullOrWhiteSpace($JdbcUrl) -or -not $JdbcUrl.StartsWith("jdbc:postgresql://")) {
        throw "$Label must start with 'jdbc:postgresql://'."
    }
    $uri = $null
    if (-not [System.Uri]::TryCreate($JdbcUrl.Substring(5), [System.UriKind]::Absolute, [ref]$uri)) {
        throw "$Label is not a valid JDBC PostgreSQL URI."
    }
    if (-not [string]::IsNullOrEmpty($uri.UserInfo)) {
        throw "$Label must not embed username/password credentials in the URL."
    }
    if ([string]::IsNullOrWhiteSpace($uri.Host) -or [string]::IsNullOrWhiteSpace($uri.AbsolutePath) -or $uri.AbsolutePath -eq "/") {
        throw "$Label must contain both hostname and database name."
    }
    if ($uri.Query -notmatch "(^|[?&])sslmode=(verify-full|require)($|&)") {
        throw "$Label must require SSL (sslmode=verify-full or sslmode=require)."
    }
    return $uri
}

function Assert-SafeRehearsalHost {
    param(
        [Parameter(Mandatory = $true)][string]$CandidateHost,
        [Parameter(Mandatory = $true)][string]$ProdDirectHost,
        [Parameter(Mandatory = $true)][string]$ProdPoolerHost,
        [Parameter(Mandatory = $true)][string]$FieldName
    )
    $blockedHosts = @(
        "ep-falling-tree-biovm80t.c-5.ap-southeast-1.aws.neon.tech",
        "ep-falling-tree-biovm80t-pooler.c-5.ap-southeast-1.aws.neon.tech",
        $ProdDirectHost,
        $ProdPoolerHost
    )
    if ($blockedHosts -contains $CandidateHost -or $CandidateHost -match "hookguard-dev") {
        throw "SAFETY ABORT: $FieldName targets a forbidden production or development Neon host."
    }
}

function Invoke-ProcessCapture {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [Parameter(Mandatory = $true)][string]$Arguments
    )
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $FilePath
    $psi.Arguments = $Arguments
    $psi.RedirectStandardError = $true
    $psi.RedirectStandardOutput = $true
    $psi.UseShellExecute = $false
    $proc = [System.Diagnostics.Process]::Start($psi)
    $stdout = $proc.StandardOutput.ReadToEnd()
    $stderr = $proc.StandardError.ReadToEnd()
    $proc.WaitForExit()
    return [pscustomobject]@{ ExitCode = $proc.ExitCode; Output = "$stdout`n$stderr" }
}

function Assert-Java21RuntimeAndMaven {
    $javaCmd = Get-Command java -ErrorAction SilentlyContinue
    $mvnCmd = Get-Command mvn -ErrorAction SilentlyContinue
    if (-not $javaCmd) { throw "Java 21 ('java') must be available on PATH." }
    if (-not $mvnCmd) { throw "Maven ('mvn') must be available on PATH (no mvnw wrapper exists in this repository)." }

    $javaCheck = Invoke-ProcessCapture -FilePath $javaCmd.Source -Arguments "-version"
    if ($javaCheck.ExitCode -ne 0 -or $javaCheck.Output -notmatch 'version "21(\.|")') {
        throw "java -version must report Java 21."
    }

    $mvnCheck = Invoke-ProcessCapture -FilePath $mvnCmd.Source -Arguments "-version"
    if ($mvnCheck.ExitCode -ne 0 -or $mvnCheck.Output -notmatch 'Java version:\s*21(\.|,|\s|$)') {
        throw "mvn -version must report Java 21 before building."
    }
    return @{ Java = $javaCmd.Source; Mvn = $mvnCmd.Source }
}

$savedEnv = $null
$projectDir = "C:\Users\pavan\OneDrive\Desktop\HookGuard"
$jarPath = Join-Path $projectDir "target\hookguard-0.0.1-SNAPSHOT.jar"

try {
    Set-Location $projectDir
    $savedEnv = Save-HookGuardProcessEnv

    $tools = Assert-Java21RuntimeAndMaven

    $listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, 8081)
    try { $listener.Start(); $listener.Stop() } catch { throw "Port 8081 is already in use." }

    Write-Host "STAGE A BACKUP REHEARSAL (V1-V5 Schema + ddl-auto=validate). Never target production or dev." -ForegroundColor Yellow
    $expectedBackupDirectHost = (Read-Host "Enter backup branch DIRECT hostname (without -pooler.)").Trim().ToLowerInvariant()
    $prodHostInput = (Read-Host "Enter PRODUCTION direct hostname to explicitly block").Trim().ToLowerInvariant()
    $expectedDbName = (Read-Host "Enter expected backup database name (e.g. neondb)").Trim()

    if ([string]::IsNullOrWhiteSpace($expectedBackupDirectHost) -or [string]::IsNullOrWhiteSpace($prodHostInput) -or [string]::IsNullOrWhiteSpace($expectedDbName)) {
        throw "Backup host, blocked production host, and database name are required."
    }
    if ($expectedBackupDirectHost -like "*-pooler.*") {
        throw "Expected backup direct hostname must NOT contain '-pooler.'."
    }
    $prodDirectHost = $prodHostInput -replace '^([^.]+)-pooler\.', '$1.'
    $prodPoolerHost = $prodDirectHost -replace '^([^.]+)\.', '$1-pooler.'
    Assert-SafeRehearsalHost -CandidateHost $expectedBackupDirectHost -ProdDirectHost $prodDirectHost -ProdPoolerHost $prodPoolerHost -FieldName "Expected backup hostname"

    $flywayUrl = Read-PlainFromSecureString (Read-Host -AsSecureString "Enter backup DIRECT JDBC URL (SPRING_FLYWAY_URL)")
    $runtimeUrl = Read-PlainFromSecureString (Read-Host -AsSecureString "Enter backup POOLED JDBC URL (HOOKGUARD_DB_URL)")
    $dbUser = Read-PlainFromSecureString (Read-Host -AsSecureString "Enter backup DB username")
    $dbPass = Read-PlainFromSecureString (Read-Host -AsSecureString "Enter backup DB password")
    $testEncKey = Read-PlainFromSecureString (Read-Host -AsSecureString "Enter NON-PRODUCTION 32-byte Base64 AES-256 test key")
    $baselineChoice = (Read-Host "Does the backup DB lack flyway_schema_history? Type YES only if baselining V1, otherwise NO").Trim().ToUpperInvariant()

    if ([string]::IsNullOrWhiteSpace($dbUser) -or [string]::IsNullOrWhiteSpace($dbPass)) {
        throw "Backup DB username and password must not be empty."
    }
    try {
        if ([Convert]::FromBase64String($testEncKey).Length -ne 32) { throw "Invalid length" }
    } catch {
        throw "Test encryption key must decode to exactly 32 bytes Base64."
    }

    $flywayUri = Parse-PostgresJdbcUri -JdbcUrl $flywayUrl -Label "SPRING_FLYWAY_URL"
    $runtimeUri = Parse-PostgresJdbcUri -JdbcUrl $runtimeUrl -Label "HOOKGUARD_DB_URL"
    $flywayHost = $flywayUri.Host.ToLowerInvariant()
    $runtimeHost = $runtimeUri.Host.ToLowerInvariant()
    $expectedBackupPoolerHost = $expectedBackupDirectHost -replace '^([^.]+)\.', '$1-pooler.'

    Assert-SafeRehearsalHost -CandidateHost $flywayHost -ProdDirectHost $prodDirectHost -ProdPoolerHost $prodPoolerHost -FieldName "SPRING_FLYWAY_URL"
    Assert-SafeRehearsalHost -CandidateHost $runtimeHost -ProdDirectHost $prodDirectHost -ProdPoolerHost $prodPoolerHost -FieldName "HOOKGUARD_DB_URL"

    if ($flywayHost -ne $expectedBackupDirectHost -or $flywayHost -like "*-pooler.*") {
        throw "SAFETY ABORT: SPRING_FLYWAY_URL host does not match expected DIRECT backup endpoint."
    }
    if ($runtimeHost -ne $expectedBackupPoolerHost -or $runtimeHost -notlike "*-pooler.*") {
        throw "SAFETY ABORT: HOOKGUARD_DB_URL host does not match expected POOLED backup endpoint ($expectedBackupPoolerHost)."
    }
    if ($flywayUri.AbsolutePath.TrimStart('/') -ne $expectedDbName -or $runtimeUri.AbsolutePath.TrimStart('/') -ne $expectedDbName) {
        throw "SAFETY ABORT: Database name mismatch against expected database '$expectedDbName'."
    }

    Write-Host "Host consistency validated (Direct=$flywayHost, Pooled=$runtimeHost, DB=$expectedDbName, Port=8081, Stage=A)." -ForegroundColor Cyan
    Write-Host "REMINDER: Host validation checks string equality only -- confirm in Neon Console that [$flywayHost] is your isolated backup branch." -ForegroundColor Yellow
    if ((Read-Host "Type YES after confirming the backup branch in Neon Console and running pre-migration SQL checks") -ne "YES") {
        throw "Stage A aborted by operator."
    }

    & $tools.Mvn -o -q -DskipTests package
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path $jarPath)) {
        throw "Maven package build failed."
    }

    [Environment]::SetEnvironmentVariable("SERVER_PORT", "8081", "Process")
    [Environment]::SetEnvironmentVariable("SPRING_JPA_HIBERNATE_DDL_AUTO", "validate", "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_SCHEDULER_ENABLED", "false", "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_DEFAULT_ORG_OWNER_EMAIL", "", "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_CORS_ALLOWED_ORIGINS", "http://localhost:5173", "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_COOKIE_SECURE", "false", "Process")
    [Environment]::SetEnvironmentVariable("SPRING_FLYWAY_ENABLED", "true", "Process")
    [Environment]::SetEnvironmentVariable("SPRING_FLYWAY_URL", $flywayUrl, "Process")
    [Environment]::SetEnvironmentVariable("SPRING_FLYWAY_USER", $dbUser, "Process")
    [Environment]::SetEnvironmentVariable("SPRING_FLYWAY_PASSWORD", $dbPass, "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_DB_URL", $runtimeUrl, "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_DB_USERNAME", $dbUser, "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_DB_PASSWORD", $dbPass, "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_SECRET_ENCRYPTION_KEY", $testEncKey, "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_SECRET_ENCRYPTION_KEY_VERSION", "v1", "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_SECRET_ALLOW_PLAINTEXT_READ", "true", "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_SECRET_MIGRATE_PLAINTEXT_ON_STARTUP", "false", "Process")

    if ($baselineChoice -eq "YES") {
        [Environment]::SetEnvironmentVariable("SPRING_FLYWAY_BASELINE_ON_MIGRATE", "true", "Process")
        [Environment]::SetEnvironmentVariable("SPRING_FLYWAY_BASELINE_VERSION", "1", "Process")
        [Environment]::SetEnvironmentVariable("SPRING_FLYWAY_BASELINE_DESCRIPTION", "Existing HookGuard core schema", "Process")
    } else {
        [Environment]::SetEnvironmentVariable("SPRING_FLYWAY_BASELINE_ON_MIGRATE", "false", "Process")
    }

    Write-Host "Starting Stage A on port 8081. Verify Flyway + SchemaValidator logs and http://127.0.0.1:8081/api/health, then press Ctrl+C." -ForegroundColor Green
    Write-Host "IMPORTANT: Startup, Ctrl+C, or zero exit code alone does NOT prove migration success -- verify with Post-Migration SQL checks." -ForegroundColor Yellow
    & $tools.Java -jar $jarPath
    if (@(0, 130, -1073741510) -notcontains $LASTEXITCODE) {
        throw "Application failed unexpectedly with exit code $LASTEXITCODE."
    }
} finally {
    Restore-HookGuardProcessEnv -Snapshot $savedEnv
    Write-Host "Original process environment variables restored." -ForegroundColor DarkGray
}
```

---

## 4. Stage B: Controlled Signing-Secret Encryption Migration

`V4` widens `webhook_endpoints.signing_secret` to `VARCHAR(512)` without altering existing plaintext `whsec_...` values, and `SecretEncryptionService` continues reading legacy `whsec_...` rows while `HOOKGUARD_SECRET_ALLOW_PLAINTEXT_READ=true`. Execute **Stage B** on the verified backup branch **only after** Stage A passes all Post-Migration SQL checks (Section 5).

Because pressing `Ctrl+C` in Windows PowerShell sends `CTRL_C_EVENT` to both the child JVM and the parent PowerShell host, **save Stage B below as a script file (for example, `stage-b.ps1`) and run Pass 1 and Pass 2 in two separate PowerShell sessions**—do **not** paste the top-level `param(...)` script line-by-line into the interactive console:

- **Pass 1:** `.\stage-b.ps1 -Pass Pass1`
- **Pass 2 (in a fresh session after SQL + delivery verification):** `.\stage-b.ps1 -Pass Pass2`

1. **Preserve backup & recovery point** before starting Stage B.
2. **Confirm Stage A SQL checks passed** (`flyway_schema_history` versions `1`–`5` `success = true`, preserved counts, zero missing organization assignments).
3. **Run Stage B Pass 1 (`.\stage-b.ps1 -Pass Pass1` -> `HOOKGUARD_SECRET_MIGRATE_PLAINTEXT_ON_STARTUP=true`, `HOOKGUARD_SECRET_ALLOW_PLAINTEXT_READ=true`):** Independently validates backup branch inputs, confirms Java 21 for both `java` and `mvn`, uses a non-production 32-byte Base64 AES-256 test key, confirms log `Encrypted <N> legacy plaintext webhook signing secret(s) at rest`, and restores all original `Process` env vars in `finally` when stopped (`Ctrl+C`).
4. **Verify encryption SQL (`unencrypted_count = 0`) and test webhook delivery** on the rehearsal branch before proceeding to Pass 2. Stopping Pass 1 does **not** prove encryption completed—confirm with SQL first.
5. **Run Stage B Pass 2 in a separate PowerShell session (`.\stage-b.ps1 -Pass Pass2` -> `HOOKGUARD_SECRET_MIGRATE_PLAINTEXT_ON_STARTUP=false`, `HOOKGUARD_SECRET_ALLOW_PLAINTEXT_READ=false`):** Independently re-validates the backup branch and safety checks, restores `Process` env vars in `finally`, verifies startup (`ddl-auto=validate`), `GET http://127.0.0.1:8081/api/health` (`UP`), and confirms webhook verification/delivery still succeed with plaintext reads disabled.
6. **Decommission legacy `v0` after sender migration:** Keep `HOOKGUARD_WEBHOOK_ALLOW_LEGACY_V0=true` until webhook senders upgrade to `t=<epoch>,v1=<hex>`, then set `HOOKGUARD_WEBHOOK_ALLOW_LEGACY_V0=false`.

### PowerShell 5.1 Stage B Rehearsal Script (Save as `stage-b.ps1`; Run Pass 1 and Pass 2 in Separate Sessions)

```powershell
# STAGE B REHEARSAL (Save as stage-b.ps1; run Pass1 first, verify SQL/delivery, then run Pass2 in a separate session)
param(
    [Parameter(Mandatory = $false)]
    [ValidateSet("Pass1", "Pass2")]
    [string]$Pass
)

$ErrorActionPreference = "Stop"

$HookGuardEnvPattern = '^(SPRING_|HOOKGUARD_|SERVER_PORT$|JAVA_TOOL_OPTIONS$|_JAVA_OPTIONS$)'

function Save-HookGuardProcessEnv {
    $snapshot = @{}
    $processVars = [Environment]::GetEnvironmentVariables("Process")
    foreach ($key in $processVars.Keys) {
        $name = [string]$key
        if ($name -match $HookGuardEnvPattern) {
            $snapshot[$name] = [string]$processVars[$key]
        }
    }
    foreach ($name in @($snapshot.Keys)) {
        [Environment]::SetEnvironmentVariable($name, $null, "Process")
    }
    return $snapshot
}

function Restore-HookGuardProcessEnv {
    param([hashtable]$Snapshot)
    if ($null -eq $Snapshot) {
        return
    }
    $currentVars = [Environment]::GetEnvironmentVariables("Process")
    foreach ($key in @($currentVars.Keys)) {
        $name = [string]$key
        if ($name -match $HookGuardEnvPattern -and -not $Snapshot.ContainsKey($name)) {
            [Environment]::SetEnvironmentVariable($name, $null, "Process")
        }
    }
    foreach ($entry in $Snapshot.GetEnumerator()) {
        [Environment]::SetEnvironmentVariable($entry.Key, $entry.Value, "Process")
    }
}

function Read-PlainFromSecureString {
    param([Parameter(Mandatory = $true)][Security.SecureString]$SecureValue)
    $bstr = [System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($SecureValue)
    try {
        return [System.Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
    } finally {
        if ($bstr -ne [IntPtr]::Zero) {
            [System.Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
        }
    }
}

function Parse-PostgresJdbcUri {
    param(
        [Parameter(Mandatory = $true)][string]$JdbcUrl,
        [Parameter(Mandatory = $true)][string]$Label
    )
    if ([string]::IsNullOrWhiteSpace($JdbcUrl) -or -not $JdbcUrl.StartsWith("jdbc:postgresql://")) {
        throw "$Label must start with 'jdbc:postgresql://'."
    }
    $uri = $null
    if (-not [System.Uri]::TryCreate($JdbcUrl.Substring(5), [System.UriKind]::Absolute, [ref]$uri)) {
        throw "$Label is not a valid JDBC PostgreSQL URI."
    }
    if (-not [string]::IsNullOrEmpty($uri.UserInfo)) {
        throw "$Label must not embed username/password credentials in the URL."
    }
    if ([string]::IsNullOrWhiteSpace($uri.Host) -or [string]::IsNullOrWhiteSpace($uri.AbsolutePath) -or $uri.AbsolutePath -eq "/") {
        throw "$Label must contain both hostname and database name."
    }
    if ($uri.Query -notmatch "(^|[?&])sslmode=(verify-full|require)($|&)") {
        throw "$Label must require SSL (sslmode=verify-full or sslmode=require)."
    }
    return $uri
}

function Assert-SafeRehearsalHost {
    param(
        [Parameter(Mandatory = $true)][string]$CandidateHost,
        [Parameter(Mandatory = $true)][string]$ProdDirectHost,
        [Parameter(Mandatory = $true)][string]$ProdPoolerHost,
        [Parameter(Mandatory = $true)][string]$FieldName
    )
    $blockedHosts = @(
        "ep-falling-tree-biovm80t.c-5.ap-southeast-1.aws.neon.tech",
        "ep-falling-tree-biovm80t-pooler.c-5.ap-southeast-1.aws.neon.tech",
        $ProdDirectHost,
        $ProdPoolerHost
    )
    if ($blockedHosts -contains $CandidateHost -or $CandidateHost -match "hookguard-dev") {
        throw "SAFETY ABORT: $FieldName targets a forbidden production or development Neon host."
    }
}

function Invoke-ProcessCapture {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [Parameter(Mandatory = $true)][string]$Arguments
    )
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $FilePath
    $psi.Arguments = $Arguments
    $psi.RedirectStandardError = $true
    $psi.RedirectStandardOutput = $true
    $psi.UseShellExecute = $false
    $proc = [System.Diagnostics.Process]::Start($psi)
    $stdout = $proc.StandardOutput.ReadToEnd()
    $stderr = $proc.StandardError.ReadToEnd()
    $proc.WaitForExit()
    return [pscustomobject]@{ ExitCode = $proc.ExitCode; Output = "$stdout`n$stderr" }
}

function Assert-Java21RuntimeAndMaven {
    $javaCmd = Get-Command java -ErrorAction SilentlyContinue
    $mvnCmd = Get-Command mvn -ErrorAction SilentlyContinue
    if (-not $javaCmd) { throw "Java 21 ('java') must be available on PATH." }
    if (-not $mvnCmd) { throw "Maven ('mvn') must be available on PATH (no mvnw wrapper exists in this repository)." }

    $javaCheck = Invoke-ProcessCapture -FilePath $javaCmd.Source -Arguments "-version"
    if ($javaCheck.ExitCode -ne 0 -or $javaCheck.Output -notmatch 'version "21(\.|")') {
        throw "java -version must report Java 21."
    }

    $mvnCheck = Invoke-ProcessCapture -FilePath $mvnCmd.Source -Arguments "-version"
    if ($mvnCheck.ExitCode -ne 0 -or $mvnCheck.Output -notmatch 'Java version:\s*21(\.|,|\s|$)') {
        throw "mvn -version must report Java 21 before building."
    }
    return @{ Java = $javaCmd.Source; Mvn = $mvnCmd.Source }
}

$savedEnv = $null
$projectDir = "C:\Users\pavan\OneDrive\Desktop\HookGuard"
$jarPath = Join-Path $projectDir "target\hookguard-0.0.1-SNAPSHOT.jar"

try {
    Set-Location $projectDir
    $savedEnv = Save-HookGuardProcessEnv

    if ([string]::IsNullOrWhiteSpace($Pass)) {
        $Pass = (Read-Host "Select Stage B pass to run in this terminal (Pass1 or Pass2)").Trim()
    }
    if ($Pass -ne "Pass1" -and $Pass -ne "Pass2") {
        throw "Invalid pass selection '$Pass'. Expected 'Pass1' or 'Pass2'."
    }

    $tools = Assert-Java21RuntimeAndMaven
    $listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, 8081)
    try { $listener.Start(); $listener.Stop() } catch { throw "Port 8081 is already in use before Stage B $Pass." }

    Write-Host "STAGE B ($Pass) ENCRYPTION REHEARSAL (Backup branch only -- NEVER use production encryption keys)." -ForegroundColor Yellow
    $expectedBackupDirectHost = (Read-Host "Enter backup branch DIRECT hostname (without -pooler.)").Trim().ToLowerInvariant()
    $prodHostInput = (Read-Host "Enter PRODUCTION direct hostname to explicitly block").Trim().ToLowerInvariant()
    $expectedDbName = (Read-Host "Enter expected backup database name (e.g. neondb)").Trim()

    if ($expectedBackupDirectHost -like "*-pooler.*") { throw "Expected backup direct hostname must NOT contain '-pooler.'." }
    $prodDirectHost = $prodHostInput -replace '^([^.]+)-pooler\.', '$1.'
    $prodPoolerHost = $prodDirectHost -replace '^([^.]+)\.', '$1-pooler.'
    Assert-SafeRehearsalHost -CandidateHost $expectedBackupDirectHost -ProdDirectHost $prodDirectHost -ProdPoolerHost $prodPoolerHost -FieldName "Expected backup hostname"

    $flywayUrl = Read-PlainFromSecureString (Read-Host -AsSecureString "Enter backup DIRECT JDBC URL (SPRING_FLYWAY_URL)")
    $runtimeUrl = Read-PlainFromSecureString (Read-Host -AsSecureString "Enter backup POOLED JDBC URL (HOOKGUARD_DB_URL)")
    $dbUser = Read-PlainFromSecureString (Read-Host -AsSecureString "Enter backup DB username")
    $dbPass = Read-PlainFromSecureString (Read-Host -AsSecureString "Enter backup DB password")
    $testEncKey = Read-PlainFromSecureString (Read-Host -AsSecureString "Enter NON-PRODUCTION 32-byte Base64 AES-256 test key")

    if ([string]::IsNullOrWhiteSpace($dbUser) -or [string]::IsNullOrWhiteSpace($dbPass)) {
        throw "Backup DB username and password must not be empty."
    }
    try {
        if ([Convert]::FromBase64String($testEncKey).Length -ne 32) { throw "Invalid key length" }
    } catch {
        throw "Non-production encryption key must decode to exactly 32 bytes Base64."
    }

    $flywayUri = Parse-PostgresJdbcUri -JdbcUrl $flywayUrl -Label "SPRING_FLYWAY_URL"
    $runtimeUri = Parse-PostgresJdbcUri -JdbcUrl $runtimeUrl -Label "HOOKGUARD_DB_URL"
    $flywayHost = $flywayUri.Host.ToLowerInvariant()
    $runtimeHost = $runtimeUri.Host.ToLowerInvariant()
    $expectedBackupPoolerHost = $expectedBackupDirectHost -replace '^([^.]+)\.', '$1-pooler.'

    Assert-SafeRehearsalHost -CandidateHost $flywayHost -ProdDirectHost $prodDirectHost -ProdPoolerHost $prodPoolerHost -FieldName "SPRING_FLYWAY_URL"
    Assert-SafeRehearsalHost -CandidateHost $runtimeHost -ProdDirectHost $prodDirectHost -ProdPoolerHost $prodPoolerHost -FieldName "HOOKGUARD_DB_URL"

    if ($flywayHost -ne $expectedBackupDirectHost -or $flywayHost -like "*-pooler.*") { throw "SAFETY ABORT: SPRING_FLYWAY_URL host mismatch." }
    if ($runtimeHost -ne $expectedBackupPoolerHost -or $runtimeHost -notlike "*-pooler.*") { throw "SAFETY ABORT: HOOKGUARD_DB_URL host mismatch." }
    if ($flywayUri.AbsolutePath.TrimStart('/') -ne $expectedDbName -or $runtimeUri.AbsolutePath.TrimStart('/') -ne $expectedDbName) { throw "SAFETY ABORT: DB name mismatch." }

    Write-Host "REMINDER: Independently confirm in Neon Console that [$flywayHost] is the SAME isolated backup branch verified in Stage A." -ForegroundColor Yellow
    if ($Pass -eq "Pass1") {
        if ((Read-Host "Type YES to confirm Stage A SQL checks passed, backup branch verified in Neon Console, and key is non-production") -ne "YES") {
            throw "Stage B Pass 1 aborted."
        }
        $migrateFlag = "true"
        $plaintextReadFlag = "true"
    } else {
        if ((Read-Host "Type YES to confirm unencrypted_count = 0 in SQL, Pass 1 delivery passed, and backup branch verified in Neon Console") -ne "YES") {
            throw "Stage B Pass 2 aborted."
        }
        $migrateFlag = "false"
        $plaintextReadFlag = "false"
    }

    if (-not (Test-Path $jarPath)) {
        & $tools.Mvn -o -q -DskipTests package
        if ($LASTEXITCODE -ne 0 -or -not (Test-Path $jarPath)) { throw "Maven package build failed." }
    }

    [Environment]::SetEnvironmentVariable("SERVER_PORT", "8081", "Process")
    [Environment]::SetEnvironmentVariable("SPRING_JPA_HIBERNATE_DDL_AUTO", "validate", "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_SCHEDULER_ENABLED", "false", "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_DEFAULT_ORG_OWNER_EMAIL", "", "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_CORS_ALLOWED_ORIGINS", "http://localhost:5173", "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_COOKIE_SECURE", "false", "Process")
    [Environment]::SetEnvironmentVariable("SPRING_FLYWAY_ENABLED", "true", "Process")
    [Environment]::SetEnvironmentVariable("SPRING_FLYWAY_BASELINE_ON_MIGRATE", "false", "Process")
    [Environment]::SetEnvironmentVariable("SPRING_FLYWAY_URL", $flywayUrl, "Process")
    [Environment]::SetEnvironmentVariable("SPRING_FLYWAY_USER", $dbUser, "Process")
    [Environment]::SetEnvironmentVariable("SPRING_FLYWAY_PASSWORD", $dbPass, "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_DB_URL", $runtimeUrl, "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_DB_USERNAME", $dbUser, "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_DB_PASSWORD", $dbPass, "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_SECRET_ENCRYPTION_KEY", $testEncKey, "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_SECRET_ENCRYPTION_KEY_VERSION", "v1", "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_SECRET_MIGRATE_PLAINTEXT_ON_STARTUP", $migrateFlag, "Process")
    [Environment]::SetEnvironmentVariable("HOOKGUARD_SECRET_ALLOW_PLAINTEXT_READ", $plaintextReadFlag, "Process")

    Write-Host "Starting Stage B $Pass (migrate=$migrateFlag, allowPlaintextRead=$plaintextReadFlag) on port 8081." -ForegroundColor Green
    Write-Host "IMPORTANT: Press Ctrl+C after inspecting logs, /api/health, and test delivery; process termination alone does NOT prove migration success." -ForegroundColor Yellow
    & $tools.Java -jar $jarPath
    if (@(0, 130, -1073741510) -notcontains $LASTEXITCODE) {
        throw "Stage B $Pass failed unexpectedly with exit code $LASTEXITCODE."
    }
} finally {
    Restore-HookGuardProcessEnv -Snapshot $savedEnv
    Write-Host "Original process environment variables restored after Stage B $Pass." -ForegroundColor DarkGray
}
```

*(Never run `HOOKGUARD_SECRET_MIGRATE_PLAINTEXT_ON_STARTUP=true` simultaneously with initial `V1`–`V5` schema rollout in production; run Stage A first, verify SQL, then run Stage B.)*

**Key Rotation:** Set `HOOKGUARD_SECRET_ENCRYPTION_KEY` to the new Base64 key, increment `HOOKGUARD_SECRET_ENCRYPTION_KEY_VERSION` (e.g., `v2`), and keep previous keys in `HOOKGUARD_SECRET_ENCRYPTION_PREVIOUS_KEYS=v1:<oldBase64Key>`.

---

## 5. Pre- and Post-Migration SQL Verification & Recovery Procedures

### Pre-Migration Read-Only SQL Checks (Before Stage A)

Run against the backup branch **before** running Flyway:

1. **Discover existing tables** (accounts for tables that do not yet exist on legacy databases):
   ```sql
   SELECT table_name
   FROM information_schema.tables
   WHERE table_schema = 'public'
     AND table_name IN (
       'webhook_endpoints', 'webhook_events', 'delivery_attempts',
       'app_users', 'organizations', 'organization_members',
       'organization_invitations', 'flyway_schema_history'
     )
   ORDER BY table_name;
   ```
2. **Core legacy counts (always present on `V1`+):**
   ```sql
   SELECT COUNT(*) AS webhook_endpoints_count FROM webhook_endpoints;
   SELECT COUNT(*) AS webhook_events_count FROM webhook_events;
   SELECT COUNT(*) AS delivery_attempts_count FROM delivery_attempts;
   ```
3. **Conditional checks for post-`V1` tables (run only if present in Step 1):**
   ```sql
   -- Run only if organizations / app_users / organization_members exist (V2+):
   SELECT COUNT(*) AS organizations_count FROM organizations;
   SELECT COUNT(*) AS app_users_count FROM app_users;
   SELECT COUNT(*) AS organization_members_count FROM organization_members;

   -- Run only if organization_invitations exists (V5):
   SELECT COUNT(*) AS organization_invitations_count FROM organization_invitations;

   -- Run only if webhook_endpoints.organization_id exists (V3+):
   SELECT COUNT(*) AS endpoints_without_org
   FROM webhook_endpoints
   WHERE organization_id IS NULL;

   -- Run only if flyway_schema_history exists:
   SELECT installed_rank, version, description, type, success, installed_on
   FROM flyway_schema_history
   ORDER BY installed_rank;
   ```

### Post-Migration Read-Only SQL Checks (Mandatory After Stage A)

Do **not** declare Stage A successful from Spring Boot startup logs alone. All checks below must pass:

```sql
-- 1. Require Flyway versions 1, 2, 3, 4, and 5 all present with success = true
SELECT installed_rank, version, description, type, success, installed_on
FROM flyway_schema_history
ORDER BY installed_rank;

-- 2. Verify all 7 application tables exist
SELECT table_name
FROM information_schema.tables
WHERE table_schema = 'public'
  AND table_name IN (
    'webhook_endpoints', 'webhook_events', 'delivery_attempts',
    'app_users', 'organizations', 'organization_members',
    'organization_invitations'
  )
ORDER BY table_name;

-- 3. Verify row counts match pre-migration baseline (legacy data preserved)
SELECT COUNT(*) AS webhook_endpoints_count FROM webhook_endpoints;
SELECT COUNT(*) AS webhook_events_count FROM webhook_events;
SELECT COUNT(*) AS delivery_attempts_count FROM delivery_attempts;
SELECT COUNT(*) AS organizations_count FROM organizations;
SELECT COUNT(*) AS app_users_count FROM app_users;
SELECT COUNT(*) AS organization_members_count FROM organization_members;
SELECT COUNT(*) AS organization_invitations_count FROM organization_invitations;

-- 4. Verify every endpoint has a non-null, valid organization assignment (must both be 0)
SELECT COUNT(*) AS endpoints_without_organization_id
FROM webhook_endpoints
WHERE organization_id IS NULL;

SELECT COUNT(*) AS endpoints_with_invalid_organization
FROM webhook_endpoints ep
LEFT JOIN organizations o ON o.id = ep.organization_id
WHERE o.id IS NULL;
```

### Rollback / Recovery
- **Flyway failed mid-migration:** PostgreSQL executes each migration in a transaction; a failed migration rolls back automatically leaving `flyway_schema_history` clean. Do not manually drop tables without restoring from backup.
- **Need to revert after successful migration:** Restore the Neon point-in-time / pre-migration branch snapshot, or roll back application deployment first (note `V4` widening `VARCHAR(512)` and `V5` additive table `organization_invitations` are backward-compatible with `V3` schema, **except** older application binaries cannot decrypt `enc:v1:...` rows, so if secrets were encrypted you must restore the pre-migration snapshot or keep the decryption-capable release).
