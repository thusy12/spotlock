# Local demo only. Never accept a tenant from the browser or a caller.
$ErrorActionPreference = 'Stop'
Push-Location (Split-Path $PSScriptRoot)
try {
    $query = "SELECT id FROM tenant WHERE slug='demo-studio' AND name='Demo Studio'"
    $tenant = docker compose --env-file .env -f infra/docker-compose.yml --profile infra exec -T postgres psql -U spotlock -d spotlock_booking -Atc $query
    if ($LASTEXITCODE -ne 0 -or !$tenant) { throw 'Load infra/demo-studio.sql first.' }
    $tenant = ([guid]$tenant).ToString()
    $seed = '00000000-0000-4000-8000-000000000001'
    $occupied = docker compose --env-file .env -f infra/docker-compose.yml --profile infra exec -T postgres psql -U spotlock -d spotlock_booking -Atc "SELECT id FROM tenant WHERE id='$seed'"
    if ($LASTEXITCODE -ne 0 -or ($occupied -and $tenant -ne $seed)) { throw 'Cannot reassign an existing business.' }

    $password = (Get-Content .env | Where-Object { $_ -match '^KEYCLOAK_ADMIN_PASSWORD=' }) -replace '^KEYCLOAK_ADMIN_PASSWORD=', ''
    $token = Invoke-RestMethod -Method Post -Uri 'http://localhost:8081/realms/master/protocol/openid-connect/token' -Body @{
        client_id='admin-cli'; username='admin'; password=$password; grant_type='password'
    }
    $headers = @{Authorization="Bearer $($token.access_token)"}
    $realm = 'http://localhost:8081/admin/realms/spotlock'
    $users = @(Invoke-RestMethod "$realm/users?username=demo-owner&exact=true" -Headers $headers | ForEach-Object { $_ })
    if ($users.Count -ne 1 -or $users[0].email -ne 'owner@spotlock.example') { throw 'Expected the local demo owner.' }
    $path = "$realm/users/$($users[0].id)"
    $profile = Invoke-RestMethod "$realm/users/profile" -Headers $headers
    $attribute = $profile.attributes | Where-Object name -eq 'tenant_id'
    if (!$attribute) {
        $profile.attributes += @{name='tenant_id'; multivalued=$false; permissions=@{view=@('admin'); edit=@('admin')}}
        $null = Invoke-RestMethod "$realm/users/profile" -Method Put -Headers $headers -ContentType 'application/json' -Body ($profile | ConvertTo-Json -Depth 30)
    } elseif ($attribute.permissions.edit -contains 'user') { throw 'Tenant ID must be administrator-managed.' }
    $owner = Invoke-RestMethod $path -Headers $headers
    $attrs = @{}
    if ($owner.attributes) {
        foreach ($field in $owner.attributes.PSObject.Properties) { $attrs[$field.Name] = $field.Value }
    }
    if ($attrs.tenant_id -and $attrs.tenant_id[0] -notin @($seed, $tenant)) { throw 'This owner already has a different tenant.' }
    if (!$attrs.tenant_id -or $attrs.tenant_id[0] -ne $tenant) {
        $attrs.tenant_id = @($tenant)
        $body = @{attributes=$attrs; username=$owner.username; firstName=$owner.firstName; lastName=$owner.lastName; email=$owner.email; emailVerified=$owner.emailVerified}
        $null = Invoke-RestMethod $path -Headers $headers -Method Put -ContentType 'application/json' -Body ($body | ConvertTo-Json -Depth 10)
    }
    if ((Invoke-RestMethod $path -Headers $headers).attributes.tenant_id[0] -ne $tenant) { throw 'Owner link failed.' }
    Write-Output 'Local demo-owner linked to Demo Studio.'
} finally {
    Pop-Location
}
