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

  await test.step('join and get admitted over SSE', async () => {
    // EventDetail also polls /queue/status every 10 s, which would admit the page without
    // the stream. Block that poll from before the join (an aborted request leaves the
    // queue state as it is), so only the SSE stream (/queue/stream, through the dev
    // proxy) can deliver the admission.
    await page.route('**/queue/status', (route) => route.abort());
    await page.getByRole('button', { name: 'Join Queue' }).click();
    await expect(page.getByText(/You're admitted!/)).toBeVisible({ timeout: 30_000 });
    await page.unroute('**/queue/status');
  });

  await s.holdOneSeatAndCheckout(page);
  await test.step('pay with the simulated card', async () => {
    await s.pay(page, s.CARD_SUCCESS);
    await s.expectOrderConfirmed(page);
  });
  await s.expectTicketForOrderedSeat(page);
});
