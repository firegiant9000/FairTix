// Log in, open a non-queued event, hold a seat, pay through the dev payment simulation,
// and see the order and ticket. Needs the backend from docker compose (dev profile)
// seeded by scripts/demo-seed.sh.
const { test } = require('@playwright/test');
const s = require('./steps');

test('log in, hold a seat and buy it with the simulated payment', async ({ page }) => {
  await s.logIn(page, 'usera@fairtix.demo');
  await s.openEvent(page, 'Bayou Pelicans vs Harbor Foxes');
  await s.holdOneSeatAndCheckout(page);
  await test.step('pay with the simulated card', async () => {
    await s.pay(page, s.CARD_SUCCESS);
    await s.expectOrderConfirmed(page);
  });
  await s.expectTicketForOrderedSeat(page);
});
