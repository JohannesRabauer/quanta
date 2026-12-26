# Ollama crash dumps in `%LOCALAPPDATA%\Temp\wsl-crashes` (diagnosis 2026-12-20)

## What happened
`docker logs ollama-quanta` shows 10 crashes of `llama-server` between 2026-12-17 and 2026-12-20, all identical:

```
CUDA error: unknown error
  in function ggml_backend_cuda_synchronize (or ..._get_tensor_async) ... ggml-cuda.cu:119
llama-server terminated  error="signal: aborted (core dumped)"      (some: "signal: killed")
```

Typical moment: right after `decoding image batch n/3` (vision model, 3 batches of image tokens), once with the
embedding model. Ollama then reloads the model (`reloading model reason="runner did not respond ..."`), so the app
keeps working (the failed request returns HTTP 500, which quanta retries). RestartCount=0/OOMKilled=false is
consistent: the container never dies, only the child process.

Each `SIGABRT` makes the WSL kernel's `core_pattern` (`|/wsl-capture-crash`) write the **whole process image** to
`%LOCALAPPDATA%\Temp\wsl-crashes` -> 6-8 GB per crash, 76 GB for 10 crashes.

## Most likely cause
A CUDA "unknown error" under WSL2 GPU-PV is not a code bug in quanta; it is the GPU/driver failing mid-kernel. The GPU
is an RTX 3060 *Laptop* (6 GB) that also drives Windows: `nvidia-smi` showed 5.8 / 6.1 GB in use, and Ollama plans
with ~5.0 GB free. Load: qwen3-vl:4b (31/37 layers on GPU, ~3.3 GB incl. KV) + qwen3-embedding (~1 GB) + vision
encoder compute buffer (322 MB) + 2 parallel slots x 8192 ctx. With VRAM that full, Windows
(desktop/browser/other apps) taking some, and a TDR/VRAM-oversubscription hiccup, CUDA returns "unknown error".
Host RAM is also tight (WSL limit 11.7 GiB; log shows `system_free=1.8 GiB`, "disabling mmap ... host memory
pressure"). The "killed" variants are likely the same event ending in SIGKILL.

Not the cause: container OOM, restart loop, context size (8192 is modest), ollama version (0.40.19 is recent).
I could not reproduce/confirm the exact trigger; the repo changes below reduce the likelihood and, independently,
remove the disk damage.

## Repo changes (docker-compose.ollama.yml)
1. `ulimits: core: 0` on `ollama` - no core dump, so a crash costs 0 bytes instead of ~7 GB.
2. `OLLAMA_NUM_PARALLEL=2 -> 1` and backend `QUANTA_EXTRACTION_CONCURRENCY=1` (new env override of
   `quanta.extraction.concurrency`, must equal NUM_PARALLEL). Halves KV cache + concurrent GPU work. Cost: files are
   extracted one at a time (slower; set both to 2 again if crashes stay away without it).
3. `OLLAMA_GPU_OVERHEAD=1073741824` - Ollama keeps 1 GiB VRAM free for Windows/CUDA scratch.

## Apply (needs a restart of ollama + backend, so it is NOT done yet)
```powershell
cd C:\docs\projekte\quanta
docker compose -f docker-compose.yml -f docker-compose.ollama.yml up -d ollama backend
```
(`up -d` recreates only changed services; db stays. Models are on the host volume `./ollama/data`, no re-download;
the vision model takes ~90 s to load on first use.) Verify:
```powershell
docker exec ollama-quanta sh -c "ulimit -Hc"          # expect 0
docker logs ollama-quanta 2>&1 | Select-String "CUDA error|llama-server terminated"
```

## Belt and braces against WSL dumps (system-wide, not changed by me)
- Check after a crash: `dir $env:LOCALAPPDATA\Temp\wsl-crashes` should stay empty. If `ulimits` does not stop
  the dump in your setup, disable the handler in the Docker VM (resets on `wsl --shutdown`):
  `wsl -d docker-desktop -u root sh -c "echo core > /proc/sys/kernel/core_pattern"` (plain `core` in a container
  is written inside the container filesystem; combine with `ulimits` above, which then prevents it).
- Cap damage: a weekly scheduled task that deletes `%LOCALAPPDATA%\Temp\wsl-crashes\*.dmp` older than 1 day.
- Windows GPU watchdog (only if crashes continue): raise `TdrDelay` (HKLM\SYSTEM\CurrentControlSet\Control\GraphicsDrivers,
  DWORD, e.g. 10) and reboot; update the NVIDIA driver. Close GPU-hungry Windows apps while indexing.
- Last resort: `OLLAMA_MAX_LOADED_MODELS=1` (never two models on the 6 GB GPU) at the price of reloading models
  between extract and index stages.
