// A queued event: join the waiting room, get admitted over the SSE stream (the e2e
// overlay admits every 2 s), then hold, pay and see the ticket. Uses user B, so it never
// shares a per-user ticket cap with the specs that buy as user A.
const { test, expect } = require('@playwright/test');
const s = require('./steps');

test('join the queue, get admitted, then buy a seat', async ({ page }) => {
  await s.logIn(page, 'userb@fairtix.demo');
  await s.openEvent(page, 'Nova Lane - Arena Tour Finale');

  await test.step('seats are locked until admission', async () => {
    await expect(
      page.getByText('This event requires queue admission before you can hold seats.'),
      'no Join Queue: user B already went through this queue; the queue spec needs a fresh stack ($E2E down -v, then up)',
    ).toBeVisible();
    await expect(page.locator('tr.seat-row-selectable')).toHaveCount(0);
  });

  await test.step('join and wait for admission', async () => {
    await page.getByRole('button', { name: 'Join Queue' }).click();
    // Admission arrives as an SSE "admitted" event; the WaitingRoom has no polling
    // fallback, so this also checks the stream works through the dev proxy.
    await expect(page.getByText(/You're admitted!/)).toBeVisible({ timeout: 30_000 });
  });

  await s.holdOneSeatAndCheckout(page);
  await test.step('pay with the simulated card', async () => {
    await s.pay(page, s.CARD_SUCCESS);
    await s.expectOrderConfirmed(page);
  });
  await s.expectTicketForOrderedSeat(page);
});
