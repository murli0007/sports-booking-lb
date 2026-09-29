#!/bin/bash
# Script to launch Cloudflare Tunnel pointing to the Network Load Balancer (port 8080)
# Zero memory/storage limits, completely free, HTTPS enabled.

TOOL_BIN="/Users/murligaurav/.gemini/antigravity/tools/cloudflared"

if [ ! -f "$TOOL_BIN" ]; then
    echo "cloudflared binary not found at $TOOL_BIN. Please check the installation."
    exit 1
fi

echo "Starting Cloudflare Public Tunnel for Network Load Balancer (http://127.0.0.1:8080)..."
"$TOOL_BIN" tunnel --url http://127.0.0.1:8080 --http2-origin=false
