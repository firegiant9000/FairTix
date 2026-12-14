import React from 'react';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import MyRefunds from './MyRefunds';
import api from '../api/client';

jest.mock('../api/client', () => ({
  get: jest.fn(),
  post: jest.fn(),
}));

function renderMyRefunds() {
  return render(
    <MemoryRouter>
      <MyRefunds />
    </MemoryRouter>
  );
}

const baseRefund = {
  id: 'refund-1',
  orderId: 'order-100',
  status: 'REQUESTED',
  amount: 12.5,
  reason: 'Event cancelled',
  createdAt: '2026-01-15T10:00:00.000Z',
};

beforeEach(() => jest.clearAllMocks());

test('shows error message and reloads refunds when Retry is clicked', async () => {
  api.get
    .mockRejectedValueOnce(new Error('Network down'))
    .mockResolvedValueOnce([baseRefund]);
  renderMyRefunds();
  await waitFor(() => expect(screen.getByText('Network down')).toBeInTheDocument());
  fireEvent.click(screen.getByText('Retry'));
  await waitFor(() => expect(screen.getByText('Order: order-100')).toBeInTheDocument());
  expect(api.get).toHaveBeenCalledTimes(2);
  expect(api.get).toHaveBeenNthCalledWith(2, '/api/refunds');
});

test('shows empty state with link to My Tickets when there are no refunds', async () => {
  api.get.mockResolvedValue([]);
  renderMyRefunds();
  await waitFor(() => expect(screen.getByText('You have no refund requests.')).toBeInTheDocument());
  expect(screen.getByRole('link', { name: 'My Tickets' })).toHaveAttribute('href', '/my-tickets');
});

test('renders the amount in dollars with two decimal places', async () => {
  api.get.mockResolvedValue([baseRefund]);
  renderMyRefunds();
  await waitFor(() => expect(screen.getByText('$12.50')).toBeInTheDocument());
});

test('unknown status falls back to the default badge showing the raw status', async () => {
  api.get.mockResolvedValue([{ ...baseRefund, status: 'ON_HOLD' }]);
  renderMyRefunds();
  const badge = await screen.findByText('ON_HOLD');
  expect(badge).toHaveClass('refund-status');
  expect(badge.className.trim()).toBe('refund-status');
});

test('shows Notes and Completed only when those fields are present', async () => {
  api.get.mockResolvedValue([baseRefund]);
  const { unmount } = renderMyRefunds();
  await waitFor(() => expect(screen.getByText('Order: order-100')).toBeInTheDocument());
  expect(screen.queryByText('Notes')).not.toBeInTheDocument();
  expect(screen.queryByText('Completed')).not.toBeInTheDocument();
  unmount();

  api.get.mockResolvedValue([
    {
      ...baseRefund,
      adminNotes: 'Approved by support',
      completedAt: '2026-02-01T09:00:00.000Z',
    },
  ]);
  renderMyRefunds();
  await waitFor(() => expect(screen.getByText('Approved by support')).toBeInTheDocument());
  expect(screen.getByText('Notes')).toBeInTheDocument();
  expect(screen.getByText('Completed')).toBeInTheDocument();
});
