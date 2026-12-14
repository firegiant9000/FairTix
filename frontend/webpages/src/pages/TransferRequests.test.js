import React from 'react';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import TransferRequests from './TransferRequests';
import api from '../api/client';

jest.mock('../api/client', () => ({
  get: jest.fn(),
  post: jest.fn(),
}));

function renderTransferRequests() {
  return render(<TransferRequests />);
}

const incomingRequest = {
  id: 'req-in-1', eventTitle: 'Summer Gig', seatSection: 'A', seatRow: '1', seatNumber: '5',
  fromEmail: 'sender@example.test', expiresAt: '2030-01-01T00:00:00.000Z',
};
const pendingOutgoing = {
  id: 'req-out-1', eventTitle: 'Winter Show', seatSection: 'B', seatRow: '2', seatNumber: '7',
  toEmail: 'recipient@example.test', status: 'PENDING',
};
const acceptedOutgoing = {
  id: 'req-out-2', eventTitle: 'Autumn Fair', seatSection: 'C', seatRow: '3', seatNumber: '9',
  toEmail: 'other@example.test', status: 'ACCEPTED',
};

function mockLists(incoming, outgoing) {
  api.get.mockImplementation((url) => {
    if (url === '/api/transfers/incoming') return Promise.resolve(incoming);
    if (url === '/api/transfers/outgoing') return Promise.resolve(outgoing);
    return Promise.resolve([]);
  });
}

beforeEach(() => jest.clearAllMocks());

test('renders incoming requests from the incoming call', async () => {
  mockLists([incomingRequest], []);
  renderTransferRequests();
  await waitFor(() => expect(screen.getByText('Summer Gig')).toBeInTheDocument());
  expect(screen.getByText('From: sender@example.test')).toBeInTheDocument();
  expect(screen.getByText('Accept')).toBeInTheDocument();
  expect(screen.getByText('Reject')).toBeInTheDocument();
});

test('renders outgoing requests from the outgoing call on the Sent tab', async () => {
  mockLists([], [pendingOutgoing]);
  renderTransferRequests();
  await waitFor(() => expect(screen.getByText('No pending incoming transfer requests.')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: 'Sent' }));
  expect(screen.getByText('Winter Show')).toBeInTheDocument();
  expect(screen.getByText('To: recipient@example.test')).toBeInTheDocument();
  expect(screen.getByText('PENDING')).toBeInTheDocument();
});

test.each([
  ['incoming', '/api/transfers/incoming'],
  ['outgoing', '/api/transfers/outgoing'],
])('shows the error state when the %s call fails', async (_label, failingUrl) => {
  api.get.mockImplementation((url) => {
    if (url === failingUrl) return Promise.reject(new Error('Transfers unavailable'));
    return Promise.resolve([]);
  });
  renderTransferRequests();
  await waitFor(() => expect(screen.getByText('Transfers unavailable')).toBeInTheDocument());
  expect(screen.queryByText('No pending incoming transfer requests.')).not.toBeInTheDocument();
});

test('Accept posts to the accept endpoint and reloads both lists', async () => {
  mockLists([incomingRequest], []);
  api.post.mockResolvedValue({});
  renderTransferRequests();
  await waitFor(() => expect(screen.getByText('Accept')).toBeInTheDocument());
  fireEvent.click(screen.getByText('Accept'));
  await waitFor(() => expect(api.post).toHaveBeenCalledWith('/api/transfers/req-in-1/accept'));
  await waitFor(() => expect(api.get).toHaveBeenCalledTimes(4));
  expect(api.get).toHaveBeenNthCalledWith(3, '/api/transfers/incoming');
  expect(api.get).toHaveBeenNthCalledWith(4, '/api/transfers/outgoing');
});

test('Reject posts to the reject endpoint and reloads both lists', async () => {
  mockLists([incomingRequest], []);
  api.post.mockResolvedValue({});
  renderTransferRequests();
  await waitFor(() => expect(screen.getByText('Reject')).toBeInTheDocument());
  fireEvent.click(screen.getByText('Reject'));
  await waitFor(() => expect(api.post).toHaveBeenCalledWith('/api/transfers/req-in-1/reject'));
  await waitFor(() => expect(api.get).toHaveBeenCalledTimes(4));
});

test('Cancel is shown only for a PENDING outgoing request', async () => {
  mockLists([], [pendingOutgoing, acceptedOutgoing]);
  renderTransferRequests();
  await waitFor(() => expect(screen.getByText('No pending incoming transfer requests.')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: 'Sent' }));
  await waitFor(() => expect(screen.getByText('Autumn Fair')).toBeInTheDocument());
  expect(screen.getAllByText('Cancel')).toHaveLength(1);
});

test('Cancel posts to the cancel endpoint and reloads', async () => {
  mockLists([], [pendingOutgoing]);
  api.post.mockResolvedValue({});
  renderTransferRequests();
  await waitFor(() => expect(screen.getByText('No pending incoming transfer requests.')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: 'Sent' }));
  await waitFor(() => expect(screen.getByText('Cancel')).toBeInTheDocument());
  fireEvent.click(screen.getByText('Cancel'));
  await waitFor(() => expect(api.post).toHaveBeenCalledWith('/api/transfers/req-out-1/cancel'));
  await waitFor(() => expect(api.get).toHaveBeenCalledTimes(4));
});

test('a failed action shows the action error', async () => {
  mockLists([incomingRequest], []);
  api.post.mockRejectedValue(new Error('Transfer has already been accepted'));
  renderTransferRequests();
  await waitFor(() => expect(screen.getByText('Accept')).toBeInTheDocument());
  fireEvent.click(screen.getByText('Accept'));
  await waitFor(() => expect(screen.getByText('Transfer has already been accepted')).toBeInTheDocument());
});
