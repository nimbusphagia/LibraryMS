#!/bin/bash
# Puts the public demo back to its seeded state. The demo branch on Neon goes back to the baseline
# branch (migrated, with the owner and no seed), the app restarts so Flyway applies any newer
# migration, and the seed runs again so its dates count back from today.
#
# Needs: NEON_API_KEY, NEON_PROJECT_ID, NEON_DEMO_BRANCH_ID, NEON_BASELINE_BRANCH_ID,
#        RENDER_API_KEY, RENDER_SERVICE_ID, DEMO_API_URL, DEMO_SEED_DATABASE_URL
set -euo pipefail

seed_dir="$(dirname "$0")/../seed"

# Restoring empties the demo, so first make sure the seed can be loaded afterwards
case "$DEMO_SEED_DATABASE_URL" in
  postgresql://* | postgres://*) ;;
  *)
    echo "DEMO_SEED_DATABASE_URL must start with postgresql:// (not jdbc:)" >&2
    exit 1
    ;;
esac
psql "$DEMO_SEED_DATABASE_URL" -v ON_ERROR_STOP=1 -qtAc 'SELECT 1 FROM malaga_entry LIMIT 1' > /dev/null

echo "Restoring the demo branch from the baseline"
curl -fsS -X POST \
  "https://console.neon.tech/api/v2/projects/$NEON_PROJECT_ID/branches/$NEON_DEMO_BRANCH_ID/restore" \
  -H "Authorization: Bearer $NEON_API_KEY" \
  -H "Content-Type: application/json" \
  -d "{\"source_branch_id\": \"$NEON_BASELINE_BRANCH_ID\"}" > /dev/null

echo "Restarting the app"
curl -fsS -X POST "https://api.render.com/v1/services/$RENDER_SERVICE_ID/restart" \
  -H "Authorization: Bearer $RENDER_API_KEY" > /dev/null

# The old instance keeps answering for a moment, so wait before checking
sleep 60
echo "Waiting for the app"
for _ in $(seq 1 40); do
  status=$(curl -s -o /dev/null -w '%{http_code}' "$DEMO_API_URL/api/auth/me" || true)
  # Without a session the app answers 401 once it is up
  if [ "$status" = "401" ]; then
    break
  fi
  sleep 15
done
if [ "$status" != "401" ]; then
  echo "The app did not come back (last status $status)" >&2
  exit 1
fi

echo "Loading the seed"
psql "$DEMO_SEED_DATABASE_URL" -v ON_ERROR_STOP=1 -q -f "$seed_dir/catalog.sql"
psql "$DEMO_SEED_DATABASE_URL" -v ON_ERROR_STOP=1 -q -f "$seed_dir/activity.sql"
echo "Demo reset"
