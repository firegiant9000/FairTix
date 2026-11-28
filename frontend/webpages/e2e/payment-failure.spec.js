// A declined payment issues no order, keeps the confirmed hold, and lets the buyer try
// again: card 4000… makes Checkout.js send simulatedOutcome FAILURE, then 4242… SUCCESS.
const { test, expect } = require('@playwright/test');
const s = require('./steps');

test('a declined payment can be retried with another card', async ({ page }) => {
  await s.logIn(page, 'usera@fairtix.demo');
  await s.openEvent(page, 'Bayou Pelicans vs Harbor Foxes');
  await s.holdOneSeatAndCheckout(page);

  await test.step('the declined card shows an error, not an order', async () => {
    await s.pay(page, s.CARD_FAILURE);
    await expect(page.locator('.checkout-payment-failed .checkout-error')).toBeVisible();
    await expect(page.getByRole('heading', { name: 'Order Confirmed!' })).toHaveCount(0);
  });

  await test.step('try again with a good card', async () => {
    await page.getByRole('button', { name: 'Try Again' }).click();
    await s.pay(page, s.CARD_SUCCESS);
    await s.expectOrderConfirmed(page);
  });
  await s.expectTicketForOrderedSeat(page);
});
