<#
.SYNOPSIS
    Starts the Spring AI Blog Agent Docker stack and submits a blog topic.
.DESCRIPTION
    Supports both the default multi-container stack (docker-compose.yml) and
    single-container mode (docker-compose.single.yml) with runtime parameters
    to target any OpenAI-compatible upstream LLM.
.EXAMPLE
    .\run-and-submit.ps1 "AI code tech debt"
.EXAMPLE
    .\run-and-submit.ps1 -Single -Build "Zero Trust Architecture"
.EXAMPLE
    .\run-and-submit.ps1 -LlmUrl "http://host.docker.internal:9931/v1" -LlmModel "local-model" "AI Security"
.EXAMPLE
    .\run-and-submit.ps1 -LlmUrl "http://192.168.100.190:11434/v1" -LlmModel "gemma4:12b" "Cloud Security"
#>
[CmdletBinding()]
param (
    [Parameter(Position = 0)]
    [string]$Topic,

    [switch]$Build,

    [switch]$Single,

    [Alias('LlmBaseUrl')]
    [string]$LlmUrl,

    [string]$LlmModel,

    [string]$LlmApiKey,

    [string]$LlmTimeout,

    [string]$TrustedOssUrl,

    [switch]$Recreate,

    [Alias('h')]
    [switch]$Help
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Show-Usage {
    Write-Host @'
Usage: .\run-and-submit.ps1 [OPTIONS] "<blog_topic>"

Options:
  -Build                    Build the Docker image locally instead of pulling
  -Single                   Run in single-container mode (docker-compose.single.yml)
  -LlmUrl <url>             Upstream OpenAI-compatible LLM base URL (implies -Single)
                            Example: http://host.docker.internal:9931/v1
  -LlmModel <model>         Upstream LLM model name (implies -Single)
  -LlmApiKey <key>          Upstream LLM API key (implies -Single)
  -LlmTimeout <duration>    Upstream LLM timeout, e.g. 15m (implies -Single)
  -TrustedOssUrl <url>      Optional Trusted OSS cache URL for -Build
  -Recreate                 Force container restart/recreation
  -Help                     Show this help message

Examples:
  .\run-and-submit.ps1 "AI code tech debt"
  .\run-and-submit.ps1 -Single -Build "Zero Trust Architecture"
  .\run-and-submit.ps1 -LlmUrl "http://host.docker.internal:9931/v1" -LlmModel "local-model" "AI Security"
  .\run-and-submit.ps1 -LlmUrl "http://192.168.100.190:11434/v1" -LlmModel "gemma4:12b" "Cloud Security"
'@
}

if ($Help -or [string]::IsNullOrWhiteSpace($Topic)) {
    Show-Usage
    if ($Help) { exit 0 } else { exit 1 }
}

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    Write-Error "Required command 'docker' was not found on PATH."
    exit 1
}

Push-Location -LiteralPath $PSScriptRoot
try {
    $useSingle = $Single.IsPresent
    $forceRecreate = $Build.IsPresent -or $Recreate.IsPresent

    if ($PSBoundParameters.ContainsKey('LlmUrl')) {
        $env:LLM_BASE_URL = $LlmUrl
        $useSingle = $true
        $forceRecreate = $true
    }
    if ($PSBoundParameters.ContainsKey('LlmModel')) {
        $env:LLM_MODEL = $LlmModel
        $useSingle = $true
        $forceRecreate = $true
    }
    if ($PSBoundParameters.ContainsKey('LlmApiKey')) {
        $env:LLM_API_KEY = $LlmApiKey
        $useSingle = $true
        $forceRecreate = $true
    }
    if ($PSBoundParameters.ContainsKey('LlmTimeout')) {
        $env:LLM_TIMEOUT = $LlmTimeout
        $useSingle = $true
        $forceRecreate = $true
    }
    if ($PSBoundParameters.ContainsKey('TrustedOssUrl')) {
        $env:TRUSTED_OSS_CACHE_URL = $TrustedOssUrl
    }

    $composeFile = if ($useSingle) { 'docker-compose.single.yml' } else { 'docker-compose.yml' }
    $altComposeFile = if ($useSingle) { 'docker-compose.yml' } else { 'docker-compose.single.yml' }
    $logService = if ($useSingle) { 'blog-agent' } else { 'researcher-agent' }
    $defaultImage = 'ghcr.io/jsoehner/spring-ai-blog-agent:latest'

    if ($useSingle) {
        $effectiveUrl = if ($env:LLM_BASE_URL) { $env:LLM_BASE_URL } else { 'http://host.docker.internal:9931/v1' }
        $effectiveModel = if ($env:LLM_MODEL) { $env:LLM_MODEL } else { 'local-model' }
        Write-Host "Mode: single-container ($composeFile)"
        Write-Host "LLM target: $effectiveUrl (model: $effectiveModel)"
    }

    $composeBaseArgs = @('compose', '-f', $composeFile)

    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    $expectedServices = (& docker @composeBaseArgs config --services 2>$null | Measure-Object).Count
    $runningServices = (& docker @composeBaseArgs ps --services --status=running 2>$null | Measure-Object).Count
    $ErrorActionPreference = $prevEap

    if (-not $forceRecreate -and $expectedServices -eq $runningServices -and $runningServices -gt 0) {
        Write-Host "All $runningServices containers are operational. Skipping environment restart..."
    } else {
        Write-Host "Re-initializing stack ($runningServices/$expectedServices running)..."

        $ErrorActionPreference = 'Continue'
        & docker compose -f $altComposeFile down 2>$null | Out-Null
        & docker @composeBaseArgs down 2>$null | Out-Null
        & docker rm -f supervisor-agent researcher-agent image-agent blog-agent 2>$null | Out-Null
        & git submodule update --init --recursive 2>$null | Out-Null
        $ErrorActionPreference = 'Stop'

        if (-not (Test-Path -LiteralPath 'output')) {
            New-Item -ItemType Directory -Path 'output' | Out-Null
        }

        if ($Build) {
            Write-Host "Building local image..."
            & docker @composeBaseArgs up -d --build
            if ($LASTEXITCODE -ne 0) { throw "docker compose up --build failed with exit code $LASTEXITCODE" }
        } else {
            Write-Host "Pulling latest image ($defaultImage)..."
            & docker pull $defaultImage
            if ($LASTEXITCODE -ne 0) { throw "docker pull failed with exit code $LASTEXITCODE" }

            Write-Host "Starting containers with $composeFile..."
            $prevDockerConfig = $env:DOCKER_CONFIG
            try {
                $env:DOCKER_CONFIG = ''
                & docker @composeBaseArgs up -d
                if ($LASTEXITCODE -ne 0) { throw "docker compose up failed with exit code $LASTEXITCODE" }
            } finally {
                $env:DOCKER_CONFIG = $prevDockerConfig
            }
        }

        Write-Host -NoNewline "Waiting for Blog Agent API on port 8081"
        $maxAttempts = 60
        $attempt = 1
        $apiReady = $false

        while ($attempt -le $maxAttempts) {
            try {
                $health = Invoke-WebRequest -Uri 'http://localhost:8081/actuator/health' -UseBasicParsing -Method Get -TimeoutSec 5 -ErrorAction Stop
                if ($health.StatusCode -eq 200) {
                    $apiReady = $true
                    break
                }
            } catch {
                # Retry until ready
            }
            Write-Host -NoNewline "."
            Start-Sleep -Seconds 2
            $attempt++
        }
        Write-Host ""

        if ($apiReady) {
            Write-Host "Blog Agent API is up. Waiting 10 seconds for RabbitMQ to settle..."
            Start-Sleep -Seconds 10
        } else {
            throw "Timed out waiting for the Blog Agent API to start on port 8081."
        }
    }

    Write-Host "Submitting topic: `"$Topic`""
    $encodedTopic = [uri]::EscapeDataString($Topic)
    $response = Invoke-RestMethod -Uri "http://localhost:8081/blog?topics=$encodedTopic" -Method Get -TimeoutSec 30

    Write-Host "Success!"
    Write-Host "Response: $response"
    Write-Host "Topic `"$Topic`" has been queued."
    Write-Host ""
    Write-Host "Watch progress in real time:"
    Write-Host "  docker compose -f $composeFile logs -f $logService"
} catch {
    Write-Error "Failed: $($_.Exception.Message)"
    exit 1
} finally {
    Pop-Location
}
