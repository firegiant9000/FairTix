# P13: seat selection keyboard baseline

Scope: the SVG seat map (`frontend/webpages/src/components/SeatMap.js`, used by `EventDetail.js` map view)
at commit 5214294. This is a baseline of current behaviour only. No product code was changed and nothing here
is a decision or a fix. Checkout payment steps (external payment) were not touched.

## 1. Executed observations (jsdom, `SeatMap.keyboard.test.js`)

Run: `CI=true npm test -- --watchAll=false` in `frontend/webpages` (full suite 28 suites, 231 tests, all passing).
Each line below is asserted by a test in the new file; jsdom has no layout or real focus ring.

- Tab order (`userEvent.tab()`): `+`, `−`, `Reset`, then available seats in DOM order. DOM order is section
  name (alphabetical), then row label, then natural seat number. Example: Main A1, Main B2, VIP A1.
- Available seat: `role="button"`, `tabindex="0"`, accessible name `<Section> Row <R> Seat <N> — $<price> — <STATUS>`.
- Held, booked or sold seat: `role="img"`, `tabindex="-1"`, no key handler. Not reachable by Tab; keys do nothing.
- `canSelect` false (signed out, queue not admitted, ticket cap reached): every seat is `role="img"`,
  `tabindex="-1"`; keys do nothing. The map gives no reason why (no text or live region in the component).
- `Enter` and `Space` on an available seat call `onToggleSeat(seat.id)` and `preventDefault()`.
- Arrow keys, `Escape` and letter keys: no handler, not default-prevented. There is no arrow-key movement
  between seats; every available seat is its own Tab stop.
- Focus shows the tooltip (same handler as mouse enter); blur hides it.
- Selected state is only in the accessible name (`... — Selected`); no `aria-pressed` or `aria-selected`.
- The component renders no `role="alert"`, `role="status"` or `aria-live` region, so selection changes and
  caps are not announced by the map itself.
- Test run prints React warnings (`act(...)` on focus-driven tooltip updates, and a `NaN` `left` style because
  jsdom focus events carry no `clientX`). They come from the tooltip code path, not from a failing assertion.

## 2. Static observations (read from source, not executed)

- `SeatMap.js` seat `<rect>` has inline `outline: 'none'` and no focus style of its own. Whether the global
  `:focus-visible` rule in `styles/tokens.css` still draws a visible ring on the focused seat is unverified.
- Tooltip position on focus uses `e.clientX/clientY`, which a keyboard focus event does not provide in a browser
  either; where the tooltip lands for keyboard focus is unverified.
- Error handling for seat actions (hold failures, caps) lives in `EventDetail.js` and `Checkout.js`, not in
  `SeatMap`; those were not traced here.
- The list view in `EventDetail.js` (about lines 506-520) has its own `role="button"` rows with `onKeyDown`;
  not covered by this baseline.

## 3. Manual checks still needed (real browser and screen reader)

Not done. Nothing in this section has been observed.

1. Visible focus indicator on a focused seat (see the `outline: none` note above), in light and any dark theme.
2. Where the tooltip appears on keyboard focus, and whether it overlaps or is clipped.
3. Whether a focused seat scrolls into view when the map is zoomed or panned with the zoom buttons or mouse.
4. Tab order across the whole page: skip link, filters, map controls, seat stops, then the order or checkout
   button. A map with hundreds of available seats means hundreds of Tab stops; effort to cross it is unmeasured.
5. Screen reader (NVDA/JAWS/VoiceOver) behaviour: how `role="button"` on an SVG `rect` is announced, whether the
   `— Selected` suffix is announced after toggling, and whether the held/booked `role="img"` seats are read.
6. Announcement of errors and queue or cap messages when a seat cannot be selected.
7. Space key page scroll: confirm `preventDefault` stops scrolling in each browser.
8. Checkout page (`Checkout.js`) keyboard flow and error focus management; not traced at all here.

## 4. Related

Issue #204 asks for a larger keyboard feature. This document is only the starting point it can be measured
against.
