<#
  Runs the RAG evaluation with the production cloud chat model (default: Claude Haiku 5.5) and adds
  the run to evaluation/results/README.md. One command, from the repository root:

    ./evaluation/run-cloud-evaluation.ps1
    ./evaluation/run-cloud-evaluation.ps1 -Model claude-sonnet-5-5

  Needs: ANTHROPIC_API_KEY in the repo's .env (or the environment), Docker (Testcontainers) and the
  native Ollama with nomic-embed-text (embeddings stay local, as in every other run). Cost: about
  USD 0.01 per run for Claude Haiku 5.5 (32 questions, ~1,700 prompt tokens each); the application's
  daily spending cap (USD 0.05 by default) also applies inside the test.
#>
param(
  [string]$Model = 'claude-haiku-5-5',
  [string]$Label = ''
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $repo '.env'

$hasKey = [bool]$env:ANTHROPIC_API_KEY
if (-not $hasKey -and (Test-Path $envFile)) {
  $hasKey = [bool](Select-String -Path $envFile -Pattern '^\s*ANTHROPIC_API_KEY\s*=\s*\S+' -Quiet)
}
if (-not $hasKey) {
  Write-Error "ANTHROPIC_API_KEY is not set. Add it to $envFile (git-ignored) or the environment, then run again."
}
try {
  $tags = Invoke-RestMethod -Uri 'http://localhost:11434/api/tags' -TimeoutSec 5
} catch {
  Write-Error 'Ollama is not reachable on http://localhost:11434 (embeddings). Start it first.'
}
if (-not ($tags.models | Where-Object { $_.name -like 'nomic-embed-text*' })) {
  Write-Error 'nomic-embed-text is missing: ollama pull nomic-embed-text'
}

$env:CHAT_PROVIDER = 'anthropic'
$env:ANTHROPIC_CHAT_MODEL = $Model
$env:EVAL_LABEL = if ($Label) { $Label } else { $Model }
Write-Host "Evaluating $Model (label '$($env:EVAL_LABEL)'); about USD 0.01 for Claude Haiku 5.5."
Push-Location (Join-Path $repo 'api-service')
try {
  ./mvnw -B -ntp test -Prag-evaluation
  if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
} finally {
  Pop-Location
}
Write-Host "Done: evaluation/results/README.md (comparison) and evaluation/results/$($env:EVAL_LABEL).md"
