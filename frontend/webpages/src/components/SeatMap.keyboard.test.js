import React from 'react';
import { render, screen, fireEvent } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import SeatMap from './SeatMap';

// Baseline of the keyboard behaviour SeatMap has today (jsdom only, no real browser).
// See docs/experiments/p13-checkout-keyboard-baseline.md for what this does not cover.

function seat(overrides = {}) {
  return {
    id: 's1',
    section: 'Main',
    rowLabel: 'A',
    seatNumber: '1',
    status: 'AVAILABLE',
    price: 25,
    ...overrides,
  };
}

const seats = [
  seat({ id: 's1', rowLabel: 'A', seatNumber: '1' }),
  seat({ id: 's2', rowLabel: 'A', seatNumber: '2', status: 'HELD' }),
  seat({ id: 's3', rowLabel: 'B', seatNumber: '1', status: 'BOOKED' }),
  seat({ id: 's4', rowLabel: 'B', seatNumber: '2' }),
  seat({ id: 's5', section: 'VIP', rowLabel: 'A', seatNumber: '1' }),
];

function renderMap(props = {}) {
  const onToggleSeat = jest.fn();
  render(
    <SeatMap
      seats={seats}
      selectedSeatIds={new Set()}
      onToggleSeat={onToggleSeat}
      canSelect
      {...props}
    />
  );
  return onToggleSeat;
}

describe('SeatMap keyboard baseline', () => {
  test('Tab order: zoom controls first, then available seats in section/row/seat order', () => {
    renderMap();
    const names = [];
    for (let i = 0; i < 6; i += 1) {
      userEvent.tab();
      names.push(document.activeElement.getAttribute('aria-label') || document.activeElement.textContent);
    }
    expect(names[0]).toBe('+');
    expect(names[1]).toBe('−');
    expect(names[2]).toBe('Reset');
    expect(names[3]).toMatch(/^Main Row A Seat 1 /);
    expect(names[4]).toMatch(/^Main Row B Seat 2 /);
    expect(names[5]).toMatch(/^VIP Row A Seat 1 /);
  });

  test('available seats are focusable buttons; held and booked seats are not in the tab order', () => {
    renderMap();
    const buttons = screen.getAllByRole('button', { name: /Row/ });
    expect(buttons).toHaveLength(3);
    buttons.forEach((b) => expect(b).toHaveAttribute('tabindex', '0'));
    const unavailable = screen.getAllByRole('img', { name: /HELD|BOOKED/ });
    expect(unavailable).toHaveLength(2);
    unavailable.forEach((s) => expect(s).toHaveAttribute('tabindex', '-1'));
  });

  test('Enter and Space on an available seat toggle it and prevent default', () => {
    const onToggle = renderMap();
    const target = screen.getByRole('button', { name: /Main Row A Seat 1/ });
    expect(fireEvent.keyDown(target, { key: 'Enter' })).toBe(false);
    expect(fireEvent.keyDown(target, { key: ' ' })).toBe(false);
    expect(onToggle).toHaveBeenCalledTimes(2);
    expect(onToggle).toHaveBeenNthCalledWith(1, 's1');
    expect(onToggle).toHaveBeenNthCalledWith(2, 's1');
  });

  test('other keys do not toggle a seat and are not default-prevented', () => {
    const onToggle = renderMap();
    const target = screen.getByRole('button', { name: /Main Row A Seat 1/ });
    ['ArrowRight', 'ArrowDown', 'Escape', 'a'].forEach((key) => {
      expect(fireEvent.keyDown(target, { key })).toBe(true);
    });
    expect(onToggle).not.toHaveBeenCalled();
  });

  test('keys on held or booked seats do nothing', () => {
    const onToggle = renderMap();
    screen.getAllByRole('img', { name: /HELD|BOOKED/ }).forEach((s) => {
      fireEvent.keyDown(s, { key: 'Enter' });
      fireEvent.keyDown(s, { key: ' ' });
    });
    expect(onToggle).not.toHaveBeenCalled();
  });

  test('when canSelect is false no seat is a button, none is tabbable, and keys do nothing', () => {
    const onToggle = renderMap({ canSelect: false });
    expect(screen.queryAllByRole('button', { name: /Row/ })).toHaveLength(0);
    const all = screen.getAllByRole('img', { name: /Row/ });
    expect(all).toHaveLength(5);
    all.forEach((s) => {
      expect(s).toHaveAttribute('tabindex', '-1');
      fireEvent.keyDown(s, { key: 'Enter' });
    });
    expect(onToggle).not.toHaveBeenCalled();
  });

  test('focus shows the seat tooltip and blur hides it', () => {
    renderMap();
    const target = screen.getByRole('button', { name: /Main Row A Seat 1/ });
    // jsdom has no layout: getBoundingClientRect returns zeros, so only presence/text is checked.
    fireEvent.focus(target);
    expect(screen.getByText(/Row A, Seat 1/)).toBeInTheDocument();
    fireEvent.blur(target);
    expect(screen.queryByText(/Row A, Seat 1/)).not.toBeInTheDocument();
  });

  test('selected state is exposed only through the aria-label text, not aria-pressed', () => {
    renderMap({ selectedSeatIds: new Set(['s1']) });
    const target = screen.getByRole('button', { name: /Main Row A Seat 1/ });
    expect(target).toHaveAccessibleName(/Selected$/);
    expect(target).not.toHaveAttribute('aria-pressed');
  });

  test('the map exposes no error or status live region', () => {
    const { container } = render(
      <SeatMap seats={seats} selectedSeatIds={new Set()} onToggleSeat={jest.fn()} canSelect />
    );
    expect(container.querySelector('[role="alert"], [role="status"], [aria-live]')).toBeNull();
  });
});
