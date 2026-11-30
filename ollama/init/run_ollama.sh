#!/bin/bash

echo "Starting Ollama server..."
ollama serve &  # Start Ollama in the background

echo "Waiting for Ollama server to be active..."
until ollama list >/dev/null 2>&1; do
  sleep 1
done
echo "Ollama is ready"

# Models are only pulled (stored on disk), never preloaded: on a 6 GB GPU they cannot all be
# resident at once. Ollama loads them on demand and unloads them after the keep-alive period.
echo "Pulling the models..."
ollama pull qwen3-embedding:0.6b
ollama pull llama3.2:1b
ollama pull qwen3-vl:4b-instruct

echo "All models pulled. Models are loaded on demand."

# Wait indefinitely so the container stays alive
wait
