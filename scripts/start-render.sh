#!/usr/bin/env bash
set -euo pipefail

: "${DB_URL:?Set the Supabase JDBC URL in Render}"
: "${DB_USERNAME:?Set the Supabase user in Render}"
: "${DB_PASSWORD:?Set the Supabase password in Render}"

# Only the CMS listens on the public port. Keep credentials scoped to each process.
env -u DB_URL -u DB_USERNAME -u DB_PASSWORD /opt/ai/bin/python -m uvicorn main:app \
    --app-dir /app/ai-service --host 127.0.0.1 --port 8000 --workers 1 --no-access-log &
ai_pid=$!
env -u OPENAI_API_KEY -u OPENAI_MODEL java \
    -Djava.awt.headless=true -XX:+UseSerialGC -XX:ActiveProcessorCount=1 \
    -XX:TieredStopAtLevel=1 -Xms32m -Xmx240m -XX:+ExitOnOutOfMemoryError \
    -jar /app/cms.jar --spring.profiles.active=render &
cms_pid=$!

stop_services() {
    trap - EXIT TERM INT
    kill -TERM "$cms_pid" "$ai_pid" 2>/dev/null || true
    wait "$cms_pid" 2>/dev/null || true
    wait "$ai_pid" 2>/dev/null || true
}
trap stop_services EXIT
trap 'exit 0' TERM INT
# Let Render restart the container if either process stops unexpectedly.
wait -n "$cms_pid" "$ai_pid"
exit 1
