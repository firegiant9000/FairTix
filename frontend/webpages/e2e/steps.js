// Steps shared by the specs. Each runs inside test.step so a failure names the step.
const { test, expect } = require('@playwright/test');

const PASSWORD = process.env.E2E_PASSWORD || 'Demo#2026!';

// Cards for the simulated payment form; Checkout.js maps the prefix to simulatedOutcome,
// so the result is never the dev simulation's random one.
const CARD_SUCCESS = '4242 4242 4242 4242';
const CARD_FAILURE = '4000 0000 0000 0002';

async function logIn(page, email) {
  await test.step(`log in as ${email}`, async () => {
    await page.goto('/login');
    await page.getByLabel('Email').fill(email);
    await page.getByLabel('Password').fill(PASSWORD);
    await page.getByRole('button', { name: 'Log In' }).click();
    await expect(page).toHaveURL(/\/dashboard$/);
  });
}

async function openEvent(page, title) {
  await test.step(`open "${title}"`, async () => {
    await page.goto('/events');
    await page.getByPlaceholder('Search by title...').fill(title);
    // The search is debounced and swaps the list for skeletons while it loads; wait for
    // the filtered result so the click lands on a real card.
    const cards = page.locator('a.event-card');
    await expect(cards, 'event not listed: is the stack older than 7 days?').toHaveCount(1);
    await cards.filter({ hasText: title }).click();
    await expect(page).toHaveURL(/\/events\/[0-9a-f-]{36}$/);
    await expect(page.getByRole('heading', { name: title })).toBeVisible();
  });
}

async function holdOneSeatAndCheckout(page) {
  await test.step('hold one seat', async () => {
    const seat = page.locator('tr.seat-row-selectable').first();
    await expect(seat, 'no selectable seat: run bash scripts/demo-seed.sh reset').toBeVisible();
    await seat.click();
    await expect(page.getByText('1 seat selected')).toBeVisible();
    await page.getByRole('button', { name: 'Hold Seats' }).click();
    await expect(page.getByText(/Hold created/)).toBeVisible();
  });
  await test.step('confirm the hold and go to checkout', async () => {
    await page.getByRole('button', { name: 'Confirm & Checkout' }).click();
    await expect(page).toHaveURL(/\/checkout$/);
  });
}

async function pay(page, card) {
  await page.getByLabel('Card Number').fill(card);
  await page.getByRole('button', { name: /^Pay \$/ }).click();
}

async function expectOrderConfirmed(page) {
  await expect(page.getByRole('heading', { name: 'Order Confirmed!' })).toBeVisible();
  await expect(page.getByText(/^Order ID: \S+/)).toBeVisible();
}

// Reads the seat from the order summary, then checks My Tickets lists exactly that seat.
// A seat has at most one active ticket, so this identifies this run's ticket even on a
// stack reused across runs.
async function expectTicketForOrderedSeat(page) {
  const summaryRow = page.locator('.checkout-success-summary tbody tr');
  await expect(summaryRow).toHaveCount(1);
  const [section, row, number] = (await summaryRow.locator('td').allInnerTexts()).map((t) => t.trim());

  await test.step('the ticket is listed', async () => {
    await page.getByRole('link', { name: 'View My Tickets' }).click();
    await expect(page).toHaveURL(/\/my-tickets$/);
    const esc = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    const seatText = new RegExp(`Section\\s*${esc(section)}\\s*Row\\s*${esc(row)}\\s*Seat\\s*${esc(number)}$`);
    await expect(page.locator('.ticket-card-seat').filter({ hasText: seatText })).toHaveCount(1);
  });
}

module.exports = {
  CARD_SUCCESS,
  CARD_FAILURE,
  logIn,
  openEvent,
  holdOneSeatAndCheckout,
  pay,
  expectOrderConfirmed,
  expectTicketForOrderedSeat,
};
