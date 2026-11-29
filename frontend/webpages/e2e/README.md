# Browser E2E (Playwright)

Three specs drive the real app in Chromium against the Compose backend and the
CRA dev server, with no mocks. Shared steps are in [`steps.js`](steps.js).

| Spec | User | Flow |
|---|---|---|
| [`checkout.spec.js`](checkout.spec.js) | A | "Bayou Pelicans vs Harbor Foxes" (not queued) → hold one seat → confirm → pay → "Order Confirmed!" → that seat is on My Tickets |
| [`payment-failure.spec.js`](payment-failure.spec.js) | A | same event → declined card (4000…) shows the decline; no completed order or ticket → Try Again with 4242… → order and ticket |
| [`queue.spec.js`](queue.spec.js) | B | "Nova Lane - Arena Tour Finale" (queued) → seats locked → Join Queue → admitted over SSE → hold → pay → ticket |

CI runs it in the `e2e` job of [`.github/workflows/ci.yml`](../../../.github/workflows/ci.yml).
Specs live here, outside `src/`, so `npm test` (Jest) never picks them up.

## Run it locally

From the repo root, with Docker running:

```bash
# 1. A .env for the stack, only if there is none. An existing one is fine: the
#    overlay forces MailHog, Stripe off and reCAPTCHA off whatever it says. It
#    needs POSTGRES_* and a JWT_SECRET.
[ -f .env ] || cp .env.example .env    # then set JWT_SECRET (64+ characters)

# 2. Stop the dev stack first: this one uses the same host ports (8080, 5432, …).
#    Then start a separate stack: own project name, containers and database volume.
E2E="docker compose -p fairtix-e2e -f docker-compose.yml -f frontend/webpages/e2e/docker-compose.e2e.yml"
$E2E up --build -d
curl -s http://localhost:8080/actuator/health    # wait for {"status":"UP"}

# 3. Demo users (verified) and demo events.
PG_CONTAINER=fairtix-e2e-postgres bash scripts/demo-seed.sh

# 4. Run the specs. Playwright starts `npm start` on :3000 itself, or reuses one
#    already running there (outside CI).
cd frontend/webpages
npm ci
npx playwright install chromium    # once per machine
npm run e2e

# 5. Tear down, deleting the e2e database.
cd ../..
$E2E down -v
```

A full run buys two Bayou seats as user A and one Nova Lane seat as user B. CI
always starts from an empty database. On a reused local stack:

- **Bayou** allows 6 tickets per user. After a few runs, reset it from the repo root:
  `PG_CONTAINER=fairtix-e2e-postgres bash scripts/demo-seed.sh reset`.
- **The queue spec runs once per stack.** After it, user B's queue entry is
  COMPLETED (the page offers My Holds, not Join Queue), Nova Lane allows only 2
  tickets per user, and `reset` touches neither. Run the others alone with
  `npx playwright test checkout payment-failure`, or start a fresh stack.
- **Dates.** The seed puts Bayou 7 days and Nova Lane 45 days after the database
  was created, and the events list shows only upcoming events, so an old stack needs
  `$E2E down -v` and a fresh `up`; `reset` does not move the dates.
- **Fresh stack:** `$E2E down -v`, then steps 2 and 3 again.

On failure, `npx playwright show-report` opens the report; traces and
screenshots are in `test-results/`.

## What the run depends on

- **The dev profile.** Compose runs the backend with `SPRING_PROFILES_ACTIVE=dev`, the
  only profile where `fairtix.payment.allow-simulated-outcome` is true.
- **No Stripe publishable key in the dev server.** The config sets
  `REACT_APP_STRIPE_PUBLISHABLE_KEY` empty, which selects the simulated card form.
  With a reused dev server, that server's own environment wins.
- **A deterministic payment.** Card `4242 4242 4242 4242` makes `Checkout.js` send
  `simulatedOutcome: SUCCESS`, so the dev simulation's random 20% failure never applies.
- **`http://localhost:3000` exactly.** The backend's CORS and Origin checks allow it;
  `127.0.0.1:3000` is refused.
- **Verified demo users.** Checkout requires a verified email; `demo-seed.sh` sets it.
- **Fast admission.** The overlay admits from the waiting room every 2 s (default
  30 s) and shortens the admission job's lock to match.
- **Admission over SSE only.** The event page also polls `/queue/status` every
  10 s, which would admit it without the stream. The queue spec blocks that poll
  while it waits, so it passes only if the SSE stream delivers the admission
  through the dev proxy.
- **A higher auth rate limit.** The auth tier (every `/auth/*` path except
  `/auth/refresh`, `/auth/me` and `/auth/logout`) allows 10 a minute per path; the
  credential endpoints (login, register, verify, resend-verification, password reset,
  step-up) are keyed by IP, and every spec runs
  from one IP and logs in. The
  overlay sets `RATELIMIT_AUTH=100` so added specs don't hit 429; the real limit is
  covered by `RedisBackedFeaturesIT`.
