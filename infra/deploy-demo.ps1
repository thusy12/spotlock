param(
    [Parameter(Mandatory)][string]$SshTarget,
    [ValidateSet('private','free','public')][string]$Mode='private',
    [switch]$ConfigOnly
)
$ErrorActionPreference = 'Stop'
Push-Location (Split-Path $PSScriptRoot)
try {
    $options = @('-o','BatchMode=yes','-o','StrictHostKeyChecking=yes','-o','ConnectTimeout=15','-o','ServerAliveInterval=20')
    $services = @('booking-service','order-service','notification-service','ai-service','waiting-room-service','gateway')
    $jars = foreach ($service in $services) {
        $artifacts = @(Get-ChildItem -Path "services/$service/target/*.jar" -File)
        if ($artifacts.Count -ne 1) { throw "Expected one JAR for $service. Run Maven clean verify first." }
        $artifacts[0]
    }
    ssh -n @options $SshTarget 'umask 077 && mkdir -p spotlock-demo/infra/keycloak'
    if ($LASTEXITCODE) { throw 'Check the VM address and SSH host key.' }
    foreach ($jar in $jars) {
        $service = $jar.Directory.Parent.Name
        $hash = (Get-FileHash -Algorithm SHA256 $jar.FullName).Hash.ToLowerInvariant()
        $path = "spotlock-demo/services/$service/target/app.jar"
        if (!$ConfigOnly) {
            ssh -n @options $SshTarget "mkdir -p spotlock-demo/services/$service/target"
            if ($LASTEXITCODE) { throw 'Cannot prepare service directory.' }
            scp @options $jar.FullName "${SshTarget}:$path.part"
            if ($LASTEXITCODE) { throw "Upload failed for $service" }
            ssh -n @options $SshTarget "echo '$hash  $path.part' | sha256sum -c - && mv $path.part $path"
        } else {
            ssh -n @options $SshTarget "echo '$hash  $path' | sha256sum -c -"
        }
        if ($LASTEXITCODE) { throw "VM artifact mismatch for $service" }
    }
    $files = @('infra/docker-compose.yml','infra/demo.compose.yml','infra/Dockerfile','infra/Caddyfile',
        'infra/demo-vm.sh','infra/demo-smoke.py','infra/demo-mcp.py','infra/init-order.sql','infra/demo-studio.sql','infra/demo-checkout.sql')
    scp @options @files "${SshTarget}:spotlock-demo/infra/"
    if ($LASTEXITCODE) { throw 'Configuration upload failed.' }
    scp @options infra/keycloak/spotlock-realm.json "${SshTarget}:spotlock-demo/infra/keycloak/"
    if ($LASTEXITCODE) { throw 'Realm upload failed.' }
    ssh -n @options $SshTarget "cd spotlock-demo && sed -i 's/\r$//' infra/demo-vm.sh && bash infra/demo-vm.sh $Mode"
    if ($LASTEXITCODE) { throw 'VM deployment failed.' }
} finally {
    Pop-Location
}
