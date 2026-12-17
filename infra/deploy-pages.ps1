param(
    [Parameter(Mandatory)][ValidatePattern('^[a-z0-9-]+[.]duckdns[.]org$')][string]$ApiHost,
    [Parameter(Mandatory)][ValidatePattern('^[a-z0-9-]+$')][string]$Project,
    [switch]$FreeOnly,
    [switch]$Publish
)
$ErrorActionPreference = 'Stop'
Push-Location (Join-Path (Split-Path $PSScriptRoot) 'web')
$previousUrl = $env:VITE_GATEWAY_URL
$previousKey = $env:VITE_STRIPE_PUBLISHABLE_KEY
$previousMode = $env:VITE_GUEST_ONLY
try {
    $env:VITE_GATEWAY_URL = "https://$ApiHost"
    $env:VITE_GUEST_ONLY = 'true'
    if ($FreeOnly) { $env:VITE_STRIPE_PUBLISHABLE_KEY = 'disabled' }
    if ($Publish) {
        if (!$FreeOnly -and $env:VITE_STRIPE_PUBLISHABLE_KEY -cnotmatch '^pk_test_[a-zA-Z0-9]+$') {
            throw 'Set VITE_STRIPE_PUBLISHABLE_KEY for the Stripe sandbox in this shell.'
        }
        $offers = Invoke-RestMethod "https://$ApiHost/public/demo-studio/offerings"
        if (!$offers) { throw 'Demo Studio is unavailable.' }
    }
    npm.cmd test
    if ($LASTEXITCODE) { throw 'Frontend tests failed.' }
    # Windows PowerShell treats redirected Vite warnings as terminating errors.
    try {
        $ErrorActionPreference = 'Continue'
        npm.cmd run build -- --outDir target/pages --emptyOutDir
    } finally {
        $ErrorActionPreference = 'Stop'
    }
    if ($LASTEXITCODE) { throw 'Pages build failed.' }
    if ($Publish) {
        npx.cmd --yes wrangler@4.175.0 pages deploy target/pages --project-name $Project --branch main
        if ($LASTEXITCODE) { throw 'Cloudflare Pages deployment failed.' }
    }
} finally {
    $env:VITE_STRIPE_PUBLISHABLE_KEY = $previousKey
    $env:VITE_GATEWAY_URL = $previousUrl
    $env:VITE_GUEST_ONLY = $previousMode
    Pop-Location
}
