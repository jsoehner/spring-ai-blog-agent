#!/usr/bin/env bash
# run-and-submit.sh — Start the Spring AI Blog Agent stack and submit a blog topic.
# Supports multi-container mode (docker-compose.yml) and single-container mode
# (docker-compose.single.yml) with runtime upstream LLM parameters.
#
# Requires: bash 4+, docker (with compose plugin), curl

set -Eeuo pipefail
IFS=$'\n\t'

readonly SCRIPT_NAME="$(basename -- "${BASH_SOURCE[0]}")"
readonly SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
readonly HEALTH_URL="http://127.0.0.1:8081/actuator/health"
readonly SUBMIT_URL="http://127.0.0.1:8081/blog"
readonly DEFAULT_IMAGE="ghcr.io/jsoehner/spring-ai-blog-agent:latest"

usage() {
  cat <<EOF
Usage: ./${SCRIPT_NAME} [OPTIONS] "<blog_topic>"

Start the Spring AI Blog Agent stack (if needed) and queue a blog topic.

Options:
  --build                    Build the Docker image locally instead of pulling
  --single                   Run in single-container mode (docker-compose.single.yml)
  --llm-url <url>            Upstream OpenAI-compatible LLM base URL (implies --single)
                             Example: http://host.docker.internal:9931/v1
  --llm-model <model>        Upstream LLM model name (implies --single)
  --llm-api-key <key>        Upstream LLM API key (implies --single)
  --llm-timeout <duration>   Upstream LLM timeout, e.g. 15m (implies --single)
  --trusted-oss-url <url>    Optional Trusted OSS cache URL for --build
  --recreate                 Force container restart/recreation
  -h, --help                 Show this help message and exit

Examples:
  ./${SCRIPT_NAME} "AI code tech debt"
  ./${SCRIPT_NAME} --single --build "Zero Trust Architecture"
  ./${SCRIPT_NAME} --llm-url "http://host.docker.internal:9931/v1" --llm-model "local-model" "AI Security"
  ./${SCRIPT_NAME} --llm-url "http://192.168.100.190:11434/v1" --llm-model "gemma4:12b" "Cloud Security"
EOF
}

require_cmd() {
  local cmd="$1"
  if ! command -v "$cmd" >/dev/null 2>&1; then
    printf 'Error: required command not found: %s\n' "$cmd" >&2
    exit 1
  fi
}

main() {
  local build=false
  local single=false
  local recreate=false
  local llm_url=""
  local llm_model=""
  local llm_api_key=""
  local llm_timeout=""
  local trusted_oss_url=""
  local topic=""

  while [[ $# -gt 0 ]]; do
    case "$1" in
      --build)
        build=true
        recreate=true
        shift
        ;;
      --single)
        single=true
        shift
        ;;
      --recreate)
        recreate=true
        shift
        ;;
      --llm-url)
        [[ $# -ge 2 ]] || { printf 'Error: --llm-url requires a value\n' >&2; exit 1; }
        llm_url="$2"
        single=true
        recreate=true
        shift 2
        ;;
      --llm-model)
        [[ $# -ge 2 ]] || { printf 'Error: --llm-model requires a value\n' >&2; exit 1; }
        llm_model="$2"
        single=true
        recreate=true
        shift 2
        ;;
      --llm-api-key)
        [[ $# -ge 2 ]] || { printf 'Error: --llm-api-key requires a value\n' >&2; exit 1; }
        llm_api_key="$2"
        single=true
        recreate=true
        shift 2
        ;;
      --llm-timeout)
        [[ $# -ge 2 ]] || { printf 'Error: --llm-timeout requires a value\n' >&2; exit 1; }
        llm_timeout="$2"
        single=true
        recreate=true
        shift 2
        ;;
      --trusted-oss-url)
        [[ $# -ge 2 ]] || { printf 'Error: --trusted-oss-url requires a value\n' >&2; exit 1; }
        trusted_oss_url="$2"
        shift 2
        ;;
      -h|--help)
        usage
        exit 0
        ;;
      --)
        shift
        if [[ $# -gt 0 ]]; then
          topic="$1"
          shift
        fi
        break
        ;;
      -*)
        printf 'Error: unknown option: %s\n\n' "$1" >&2
        usage >&2
        exit 1
        ;;
      *)
        if [[ -z "$topic" ]]; then
          topic="$1"
        else
          printf 'Error: unexpected extra argument: %s\n\n' "$1" >&2
          usage >&2
          exit 1
        fi
        shift
        ;;
    esac
  done

  if [[ -z "$topic" ]]; then
    usage >&2
    exit 1
  fi

  require_cmd docker
  require_cmd curl

  cd -- "$SCRIPT_DIR"

  # Export runtime overrides for docker compose
  if [[ -n "$llm_url" ]]; then
    export LLM_BASE_URL="$llm_url"
  fi
  if [[ -n "$llm_model" ]]; then
    export LLM_MODEL="$llm_model"
  fi
  if [[ -n "$llm_api_key" ]]; then
    export LLM_API_KEY="$llm_api_key"
  fi
  if [[ -n "$llm_timeout" ]]; then
    export LLM_TIMEOUT="$llm_timeout"
  fi
  if [[ -n "$trusted_oss_url" ]]; then
    export TRUSTED_OSS_CACHE_URL="$trusted_oss_url"
  fi

  local compose_file="docker-compose.yml"
  local alt_compose_file="docker-compose.single.yml"
  local log_service="researcher-agent"

  if [[ "$single" == true ]]; then
    compose_file="docker-compose.single.yml"
    alt_compose_file="docker-compose.yml"
    log_service="blog-agent"
    printf 'Mode: single-container (%s)\n' "$compose_file"
    printf 'LLM target: %s (model: %s)\n' \
      "${LLM_BASE_URL:-http://host.docker.internal:9931/v1}" \
      "${LLM_MODEL:-local-model}"
  fi

  local -a compose_cmd=(docker compose -f "$compose_file")

  local expected_services running_services
  expected_services="$("${compose_cmd[@]}" config --services 2>/dev/null | wc -l | tr -d ' ')"
  running_services="$("${compose_cmd[@]}" ps --services --status=running 2>/dev/null | wc -l | tr -d ' ')"

  if [[ "$recreate" == false && "$expected_services" -eq "$running_services" && "$running_services" -gt 0 ]]; then
    printf 'All %s containers are operational. Skipping environment restart...\n' "$running_services"
  else
    printf 'Re-initializing stack (%s/%s running)...\n' "$running_services" "$expected_services"

    # Tear down both compose layouts to prevent port collisions when switching modes
    docker compose -f "$alt_compose_file" down >/dev/null 2>&1 || true
    "${compose_cmd[@]}" down >/dev/null 2>&1 || true
    docker rm -f supervisor-agent researcher-agent image-agent blog-agent >/dev/null 2>&1 || true

    git submodule update --init --recursive >/dev/null 2>&1 || true
    mkdir -p output
    chmod 777 output >/dev/null 2>&1 || true

    if [[ "$build" == true ]]; then
      printf 'Building local image...\n'
      "${compose_cmd[@]}" up -d --build
    else
      printf 'Pulling latest image (%s)...\n' "$DEFAULT_IMAGE"
      docker pull "$DEFAULT_IMAGE"
      printf 'Starting containers with %s...\n' "$compose_file"
      "${compose_cmd[@]}" up -d
    fi

    printf 'Waiting for Blog Agent API on port 8081'
    local max_attempts=30
    local attempt=1
    local api_ready=false

    while (( attempt <= max_attempts )); do
      if curl -sf --max-time 5 "$HEALTH_URL" >/dev/null 2>&1; then
        api_ready=true
        break
      fi
      printf '.'
      sleep 2
      ((attempt++))
    done
    printf '\n'

    if [[ "$api_ready" == true ]]; then
      printf 'Blog Agent API is up. Waiting 10 seconds for RabbitMQ to settle...\n'
      sleep 10
    else
      printf 'Error: timed out waiting for Blog Agent API on port 8081.\n' >&2
      exit 1
    fi
  fi

  printf 'Submitting topic: "%s"\n' "$topic"
  local response
  response="$(curl -sf --max-time 30 -G --data-urlencode "topics=${topic}" "$SUBMIT_URL")"

  printf 'Success!\n'
  printf 'Response: %s\n' "$response"
  printf 'Topic "%s" has been queued.\n\n' "$topic"
  printf 'Watch progress in real time:\n'
  printf '  docker compose -f %s logs -f %s\n' "$compose_file" "$log_service"
}

main "$@"
