# Local authentication

Public signup accepts `email`, `password` and `name`. It always creates a `fan`.
Passwords must be 8–256 characters and cannot be blank. The server trims email
addresses and treats them as case-insensitive. Login takes `email` and `password`.

| Request | Result |
| --- | --- |
| `POST /api/auth/signup` | 201, or 409 for an existing normalized email |
| `POST /api/auth/login` | 200, or 401 for invalid credentials |
| `POST /api/matches/demo/simulate` | 200 with the committed delivery, 401 for missing, invalid or expired credentials, 403 for a fan |

Both successful auth responses contain `token` and `user`. The only user
fields are `id`, `email`, `name` and `role`. Send the token in the
`Authorization: Bearer <token>` header. It expires after one hour. Keep it
out of URLs, source files and logs. Public GET endpoints and the ball
WebSocket still work without credentials.

## Create a local administrator once

Bootstrap is off by default. With PostgreSQL running and port 8080 free, run
this in PowerShell from the repository root. The launcher inherits these
process variables. It reads only PostgreSQL credentials from the root `.env`.

```powershell
$secret = Read-Host 'New admin password' -AsSecureString
try {
    $env:KRICKBUZZ_ADMIN_EMAIL = Read-Host 'New admin email'
    $env:KRICKBUZZ_ADMIN_PASSWORD = [System.Net.NetworkCredential]::new('', $secret).Password
    $env:KRICKBUZZ_ADMIN_ENABLED = 'true'
    .\run-backend.ps1
} finally {
    $env:KRICKBUZZ_ADMIN_ENABLED = $null
    $env:KRICKBUZZ_ADMIN_PASSWORD = $null
    $env:KRICKBUZZ_ADMIN_EMAIL = $null
    $secret.Dispose()
}
```

Stop that run with Ctrl+C once startup completes, then start normally with
`.\run-backend.ps1`. The account persists. Repeating bootstrap for an existing
admin leaves the password unchanged. If the email belongs to a fan, startup
stops without changing the role. Use a separate email for the administrator.
