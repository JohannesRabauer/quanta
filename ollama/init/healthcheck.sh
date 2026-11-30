#!/bin/sh
# Healthy only once every model in OLLAMA_REQUIRED_MODELS has been pulled.
LIST=$(ollama list 2>/dev/null) || exit 1
for m in $OLLAMA_REQUIRED_MODELS; do
  echo "$LIST" | grep -q -F -e "$m " || exit 1
done
exit 0
