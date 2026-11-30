#!/bin/bash

# Space-separated list, set via OLLAMA_REQUIRED_MODELS in docker-compose.ollama.yml
MODELS="${OLLAMA_REQUIRED_MODELS:-qwen3-embedding:0.6b llama3.2:1b qwen3-vl:4b-instruct}"

echo "Starting Ollama server..."
ollama serve &  # Start Ollama in the background

echo "Waiting for Ollama server to be active..."
until ollama list >/dev/null 2>&1; do
  sleep 1
done
echo "Ollama is ready"

# Models are only pulled (stored on disk), never preloaded: on a 6 GB GPU they cannot all be
# resident at once. Ollama loads them on demand and unloads them after the keep-alive period.
echo "Pulling the models: $MODELS"
for m in $MODELS; do
  ollama pull "$m"
done

echo "All models pulled. Models are loaded on demand."

# Wait indefinitely so the container stays alive
wait
