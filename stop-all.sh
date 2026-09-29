#!/bin/bash
# Stop all cluster services

echo "Stopping all backend servers, load balancer, and tunnel..."
lsof -ti :8081 | xargs kill -9 2>/dev/null || true
lsof -ti :8082 | xargs kill -9 2>/dev/null || true
lsof -ti :8083 | xargs kill -9 2>/dev/null || true
lsof -ti :8084 | xargs kill -9 2>/dev/null || true
lsof -ti :8085 | xargs kill -9 2>/dev/null || true
lsof -ti :8086 | xargs kill -9 2>/dev/null || true
lsof -ti :8080 | xargs kill -9 2>/dev/null || true
pkill -f cloudflared 2>/dev/null || true

echo "All services stopped successfully."
