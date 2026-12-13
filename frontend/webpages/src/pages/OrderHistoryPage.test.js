import React from 'react';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import OrderHistoryPage from './OrderHistoryPage';
import api from '../api/client';

jest.mock('../api/client', () => ({
  get: jest.fn(),
}));

function renderPage() {
  return render(
    <MemoryRouter>
      <OrderHistoryPage />
    </MemoryRouter>
  );
}

function makeOrder(overrides = {}) {
  return {
    id: 'order-1',
    status: 'COMPLETED',
    eventTitle: 'Test Concert',
    ticketCount: 2,
    tickets: [
      { id: 't1', section: 'A', rowLabel: '3', seatNumber: 7 },
      { id: 't2', section: 'A', rowLabel: '3', seatNumber: 8 },
    ],
    totalAmount: 25,
    currency: 'USD',
    createdAt: '2030-01-15T12:00:00Z',
    ...overrides,
  };
}

beforeEach(() => jest.resetAllMocks());

test('requests orders once on mount and shows the loading skeleton meanwhile', async () => {
  let resolve;
  api.get.mockReturnValue(new Promise((r) => { resolve = r; }));
  const { container } = renderPage();

  expect(api.get).toHaveBeenCalledTimes(1);
  expect(api.get).toHaveBeenCalledWith('/api/orders');
  expect(container.querySelectorAll('.order-card-skeleton')).toHaveLength(3);
  expect(screen.queryByText('You have no orders yet.')).not.toBeInTheDocument();

  resolve([]);
  await screen.findByText('You have no orders yet.');
  expect(container.querySelectorAll('.order-card-skeleton')).toHaveLength(0);
});

test('shows the error message, and Retry calls the API again and shows the orders', async () => {
  api.get
    .mockRejectedValueOnce(new Error('Server exploded'))
    .mockResolvedValueOnce([makeOrder()]);
  renderPage();

  expect(await screen.findByText('Server exploded')).toBeInTheDocument();
  expect(api.get).toHaveBeenCalledTimes(1);

  fireEvent.click(screen.getByRole('button', { name: 'Retry' }));

  expect(await screen.findByText('Test Concert')).toBeInTheDocument();
  expect(api.get).toHaveBeenCalledTimes(2);
  expect(screen.queryByText('Server exploded')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Retry' })).not.toBeInTheDocument();
});

test('falls back to a default message when the error has none', async () => {
  api.get.mockRejectedValueOnce(new Error(''));
  renderPage();
  expect(await screen.findByText('Failed to load orders')).toBeInTheDocument();
});

test('shows the empty state with a link to /events', async () => {
  api.get.mockResolvedValueOnce([]);
  renderPage();

  expect(await screen.findByText('You have no orders yet.')).toBeInTheDocument();
  expect(screen.getByRole('link', { name: 'upcoming events' })).toHaveAttribute('href', '/events');
});

test('treats a null response as no orders', async () => {
  api.get.mockResolvedValueOnce(null);
  renderPage();
  expect(await screen.findByText('You have no orders yet.')).toBeInTheDocument();
});

test('renders a completed order with status, seats, total and refund link', async () => {
  api.get.mockResolvedValueOnce([makeOrder({ totalAmount: 25 })]);
  renderPage();

  expect(await screen.findByText('Test Concert')).toBeInTheDocument();
  expect(screen.getByText('Completed')).toBeInTheDocument();
  expect(screen.getByText('A / Row 3 / Seat 7')).toBeInTheDocument();
  expect(screen.getByText('A / Row 3 / Seat 8')).toBeInTheDocument();
  expect(screen.getByText('$25.00 USD')).toBeInTheDocument();
  expect(screen.getByText('order-1')).toBeInTheDocument();
  expect(screen.getByRole('link', { name: 'View Refund Requests' })).toHaveAttribute('href', '/refunds');
});

test('a pending order shows its label and no refund link', async () => {
  api.get.mockResolvedValueOnce([makeOrder({ status: 'PENDING' })]);
  renderPage();

  expect(await screen.findByText('Pending')).toBeInTheDocument();
  expect(screen.queryByRole('link', { name: 'View Refund Requests' })).not.toBeInTheDocument();
});

test('a refunded order shows its label and the refund link', async () => {
  api.get.mockResolvedValueOnce([makeOrder({ status: 'REFUNDED' })]);
  renderPage();

  expect(await screen.findByText('Refunded')).toBeInTheDocument();
  expect(screen.getByRole('link', { name: 'View Refund Requests' })).toHaveAttribute('href', '/refunds');
});

test('a cancelled order shows its label and no refund link', async () => {
  api.get.mockResolvedValueOnce([makeOrder({ status: 'CANCELLED' })]);
  renderPage();

  expect(await screen.findByText('Cancelled')).toBeInTheDocument();
  expect(screen.queryByRole('link', { name: 'View Refund Requests' })).not.toBeInTheDocument();
});

test('an unknown status is shown as the raw value with no refund link', async () => {
  api.get.mockResolvedValueOnce([makeOrder({ status: 'ON_HOLD' })]);
  renderPage();

  expect(await screen.findByText('ON_HOLD')).toBeInTheDocument();
  expect(screen.queryByRole('link', { name: 'View Refund Requests' })).not.toBeInTheDocument();
});

test('a missing event title shows "Order"', async () => {
  api.get.mockResolvedValueOnce([makeOrder({ eventTitle: undefined })]);
  renderPage();

  expect(await screen.findByText('Order')).toBeInTheDocument();
  expect(screen.queryByText('Test Concert')).not.toBeInTheDocument();
});

test('formats the total to two decimals', async () => {
  api.get.mockResolvedValueOnce([makeOrder({ totalAmount: '12.5', currency: 'EUR' })]);
  renderPage();

  expect(await screen.findByText('$12.50 EUR')).toBeInTheDocument();
});
