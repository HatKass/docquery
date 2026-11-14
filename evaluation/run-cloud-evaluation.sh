#!/usr/bin/env bash
# Runs the RAG evaluation with the production cloud chat model (default: Claude Haiku 5.5) and adds the
# run to evaluation/results/README.md. One command, from the repository root:
#   ./evaluation/run-cloud-evaluation.sh [model] [label]
# Needs ANTHROPIC_API_KEY in the repo's .env (or the environment), Docker and a local Ollama with
# nomic-embed-text. About USD 0.01 per run for Claude Haiku 5.5. The key is never printed.
set -euo pipefail
repo="$(cd "$(dirname "$0")/.." && pwd)"
model="${1:-claude-haiku-5-5}"
label="${2:-$model}"
if [[ -z "${ANTHROPIC_API_KEY:-}" ]] && ! grep -Eq '^\s*ANTHROPIC_API_KEY\s*=\s*\S+' "$repo/.env" 2>/dev/null; then
  echo "ANTHROPIC_API_KEY is not set: add it to $repo/.env (git-ignored) or the environment." >&2
  exit 1
fi
if ! curl -fsS --max-time 5 http://localhost:11434/api/tags | grep -q 'nomic-embed-text'; then
  echo "Ollama with nomic-embed-text is needed on http://localhost:11434 (ollama pull nomic-embed-text)." >&2
  exit 1
fi
echo "Evaluating $model (label '$label'); about USD 0.01 for Claude Haiku 5.5."
cd "$repo/api-service"
CHAT_PROVIDER=anthropic ANTHROPIC_CHAT_MODEL="$model" EVAL_LABEL="$label" ./mvnw -B -ntp test -Prag-evaluation
echo "Done: evaluation/results/README.md and evaluation/results/$label.md"
