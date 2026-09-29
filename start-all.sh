#!/bin/bash
# Master Startup Script for Sports Booking Load Balancer & Auto-Scaling Cluster
# Runs automatically on system login or manually anytime.

DIR="/Users/murligaurav/Documents/ChatGPT/cn pbl"
cd "$DIR"

JAVA_BIN="$DIR/jdk21/Contents/Home/bin/java"
if [ ! -f "$JAVA_BIN" ]; then
    JAVA_BIN="java"
fi

CLOUDFLARED_BIN="/Users/murligaurav/.gemini/antigravity/tools/cloudflared"

mkdir -p "$DIR/logs"

echo "=== Cleaning up old processes ==="
lsof -ti :8081 | xargs kill -9 2>/dev/null || true
lsof -ti :8082 | xargs kill -9 2>/dev/null || true
lsof -ti :8083 | xargs kill -9 2>/dev/null || true
lsof -ti :8084 | xargs kill -9 2>/dev/null || true
lsof -ti :8085 | xargs kill -9 2>/dev/null || true
lsof -ti :8086 | xargs kill -9 2>/dev/null || true
lsof -ti :8080 | xargs kill -9 2>/dev/null || true
pkill -f cloudflared 2>/dev/null || true

echo "=== Starting Backend Servers ==="
# Start Server 1 (8081)
nohup "$JAVA_BIN" -jar "$DIR/backend-server/target/backend-server-0.0.1-SNAPSHOT.jar" --server.port=8081 --server.name=Server-1 > "$DIR/logs/server-8081.log" 2>&1 &

# Start Server 2 (8082)
nohup "$JAVA_BIN" -jar "$DIR/backend-server/target/backend-server-0.0.1-SNAPSHOT.jar" --server.port=8082 --server.name=Server-2 > "$DIR/logs/server-8082.log" 2>&1 &

# Start Server 3 (8083)
nohup "$JAVA_BIN" -jar "$DIR/backend-server/target/backend-server-0.0.1-SNAPSHOT.jar" --server.port=8083 --server.name=Server-3 > "$DIR/logs/server-8083.log" 2>&1 &

sleep 2

# Start Load Balancer (8080)
echo "=== Starting Load Balancer ==="
nohup "$JAVA_BIN" -jar "$DIR/load-balancer/target/load-balancer-0.0.1-SNAPSHOT.jar" > "$DIR/logs/load-balancer.log" 2>&1 &

echo "Waiting for Load Balancer to initialize..."
for i in {1..15}; do
    if curl -s -m 2 http://127.0.0.1:8080/health | grep -q "running"; then
        echo "Load Balancer is HEALTHY!"
        break
    fi
    sleep 1
done

# Start Public Cloudflare Tunnel
if [ -f "$CLOUDFLARED_BIN" ]; then
    echo "=== Starting Cloudflare Public Tunnel ==="
    nohup "$CLOUDFLARED_BIN" tunnel --url http://127.0.0.1:8080 --http2-origin=false > "$DIR/logs/tunnel.log" 2>&1 &
    
    # Wait for tunnel URL to appear in logs
    for i in {1..20}; do
        TUNNEL_URL=$(grep -o 'https://[-a-z0-9.]*\.trycloudflare\.com' "$DIR/logs/tunnel.log" | tail -n 1)
        if [ -n "$TUNNEL_URL" ]; then
            break
        fi
        sleep 1
    done

    if [ -n "$TUNNEL_URL" ]; then
        echo ""
        echo "=========================================================="
        echo "🎉 LIVE PUBLIC URL IS READY:"
        echo "🏟️  Booking Portal:     $TUNNEL_URL/booking.html"
        echo "📊  Admin Dashboard:    $TUNNEL_URL/dashboard.html"
        echo "=========================================================="
        echo "$TUNNEL_URL" > "$DIR/logs/current_public_url.txt"
        
        # Sync link to GitHub repository homepage and README
        gh repo edit murli0007/sports-booking-lb --homepage "$TUNNEL_URL/booking.html" 2>/dev/null || true
        
        # Update README.md
        sed -i '' -E "s|https://[^/]+/booking\.html|$TUNNEL_URL/booking.html|g" README.md
        sed -i '' -E "s|https://[^/]+/dashboard\.html|$TUNNEL_URL/dashboard.html|g" README.md
        git add README.md 2>/dev/null || true
        git commit -m "Auto-update live public tunnel URL" 2>/dev/null || true
        git push private-repo HEAD:main 2>/dev/null || true
    fi
fi
