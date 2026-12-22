param([switch] $Test)

$ErrorActionPreference = 'Stop'
$jdk = $env:JAVA_HOME
if (!$jdk -or !(Select-String -LiteralPath "$jdk\release" -Pattern '^JAVA_VERSION="21[."]' -Quiet -ErrorAction SilentlyContinue)) {
    $jdk = Get-ChildItem "$env:ProgramFiles\Eclipse Adoptium\jdk-21*" -Directory |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
}
if (!$jdk -or !(Test-Path "$jdk\bin\javac.exe")) {
    throw 'Set JAVA_HOME to a Java 21 JDK.'
}

# Keep the credentials and JDK selection local to the Maven process tree.
$start = [System.Diagnostics.ProcessStartInfo]::new()
$start.FileName = $env:ComSpec
$start.WorkingDirectory = Join-Path $PSScriptRoot 'backend'
$start.UseShellExecute = $false
$goal = if ($Test) { 'test' } else { 'spring-boot:run' }
$start.Arguments = "/d /c mvnw.cmd -B -ntp $goal"
$childEnv = $start.EnvironmentVariables
$childEnv['JAVA_HOME'] = $jdk
$childEnv['PATH'] = "$jdk\bin;$env:PATH"
$childEnv['SERVER_ADDRESS'] = '127.0.0.1'
$childEnv['DB_URL'] = 'jdbc:postgresql://127.0.0.1:5432/krikbuzz'

# This JDK maps India Standard Time to Asia/Calcutta, which PostgreSQL rejects.
if ([TimeZoneInfo]::Local.Id -eq 'India Standard Time') {
    $childEnv['JAVA_TOOL_OPTIONS'] = "$env:JAVA_TOOL_OPTIONS -Duser.timezone=Asia/Kolkata".Trim()
}

# Read only the two plain KEY=value entries used by compose.yaml.
$lines = Get-Content -LiteralPath (Join-Path $PSScriptRoot '.env') -Encoding UTF8
foreach ($key in 'POSTGRES_USER', 'POSTGRES_PASSWORD') {
    $entries = @($lines -cmatch "^$key=")
    if ($entries.Count -ne 1 -or [string]::IsNullOrWhiteSpace($entries[0].Substring($key.Length + 1))) {
        throw "Expected one non-empty $key entry in the root .env."
    }
    $childEnv[$key] = $entries[0].Substring($key.Length + 1)
}

$process = [System.Diagnostics.Process]::Start($start)
$process.WaitForExit()
exit $process.ExitCode
