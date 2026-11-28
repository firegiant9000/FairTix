// Playwright E2E config. The specs live in e2e/, outside src/, so Jest (`npm test`)
// never picks them up. See e2e/README.md for how to start the backend and seed it.
const { defineConfig, devices } = require('@playwright/test');

module.exports = defineConfig({
  testDir: './e2e',
  // One flow that buys a real seat; run it serially so two runs never race for seats.
  fullyParallel: false,
  workers: 1,
  retries: 0,
  timeout: 90_000,
  expect: { timeout: 15_000 },
  reporter: [['list'], ['html', { open: 'never', outputFolder: 'playwright-report' }]],
  outputDir: 'test-results',
  use: {
    // Must be exactly localhost:3000: it is in the backend's allowed origins, 127.0.0.1 is not.
    baseURL: 'http://localhost:3000',
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    command: 'npm start',
    url: 'http://localhost:3000',
    timeout: 180_000,
    reuseExistingServer: !process.env.CI,
    env: {
      BROWSER: 'none',
      // The dev proxy targets localhost:8080, and Node tries ::1 first. Anything else
      // bound to [::1]:8080 (WSL's wslrelay on Windows, for one) then swallows the API
      // calls and the app hangs at "Logging in...". Compose publishes on IPv4 too.
      NODE_OPTIONS: '--dns-result-order=ipv4first',
      // An empty key selects the simulated payment form, whatever a local .env says.
      REACT_APP_STRIPE_PUBLISHABLE_KEY: '',
    },
  },
});
