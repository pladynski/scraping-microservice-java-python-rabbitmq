#!/bin/bash
# Hosts python-scraping-service with Graftcode Gateway (gg) in its own process (ws://localhost:8101/ws).
# Needs gg (https://github.com/grft-dev/graftcode-gateway/releases) and a Python 3 with the packages from
# graft/pyproject.toml plus the NLTK "punkt_tab" data. If gg cannot find libpython, set
# HYPERTUBE_PYTHON_RUNTIME_PATH=/path/to/libpython3.x.so (and PYTHONPATH to your site-packages).
cd "$(dirname "$0")"
exec gg --runtime python --modules ./graft/ --port "${GG_PORT:-8101}" --httpPort "${GG_HTTP_PORT:-8111}"
