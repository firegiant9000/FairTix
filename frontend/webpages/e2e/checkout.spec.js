// One browser flow through the real stack: log in, open a non-queued event, hold a seat,
// pay through the dev payment simulation, and see the order and ticket.
// Needs the backend from docker compose (dev profile) seeded by scripts/demo-seed.sh.
const { test, expect } = require('@playwright/test');

const EMAIL = process.env.E2E_EMAIL || 'usera@fairtix.demo';
const PASSWORD = process.env.E2E_PASSWORD || 'Demo#2026!';
const EVENT_TITLE = 'Bayou Pelicans vs Harbor Foxes';

test('log in, hold a seat and buy it with the simulated payment', async ({ page }) => {
  await test.step('log in', async () => {
    await page.goto('/login');
    await page.getByLabel('Email').fill(EMAIL);
    await page.getByLabel('Password').fill(PASSWORD);
    await page.getByRole('button', { name: 'Log In' }).click();
    await expect(page).toHaveURL(/\/dashboard$/);
  });

  await test.step('find the event', async () => {
    await page.goto('/events');
    await page.getByPlaceholder('Search by title...').fill(EVENT_TITLE);
    await page.getByRole('link', { name: new RegExp(EVENT_TITLE) }).click();
    await expect(page.getByRole('heading', { name: EVENT_TITLE })).toBeVisible();
  });

  await test.step('hold one seat', async () => {
    const seat = page.locator('tr.seat-row-selectable').first();
    await expect(seat, 'no selectable seat: run ./scripts/demo-seed.sh reset').toBeVisible();
    await seat.click();
    await expect(page.getByText('1 seat selected')).toBeVisible();
    await page.getByRole('button', { name: 'Hold Seats' }).click();
    await expect(page.getByText(/Hold created/)).toBeVisible();
  });

  await test.step('confirm the hold and go to checkout', async () => {
    await page.getByRole('button', { name: 'Confirm & Checkout' }).click();
    await expect(page).toHaveURL(/\/checkout$/);
  });

  await test.step('pay with the simulated card', async () => {
    // 4242… makes Checkout.js send simulatedOutcome: SUCCESS, so the result is not random.
    await page.getByLabel('Card Number').fill('4242 4242 4242 4242');
    await page.getByRole('button', { name: /^Pay \$/ }).click();
    await expect(page.getByRole('heading', { name: 'Order Confirmed!' })).toBeVisible();
    await expect(page.getByText(/^Order ID: \S+/)).toBeVisible();
  });

  await test.step('the ticket is listed', async () => {
    await page.getByRole('link', { name: 'View My Tickets' }).click();
    await expect(page).toHaveURL(/\/my-tickets$/);
    await expect(page.getByText(EVENT_TITLE).first()).toBeVisible();
  });
});
