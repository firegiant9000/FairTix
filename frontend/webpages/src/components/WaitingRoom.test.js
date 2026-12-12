import React from 'react';
import { render, screen, act } from '@testing-library/react';
import WaitingRoom from './WaitingRoom';

jest.mock('../api/client', () => ({
  delete: jest.fn(),
}));

// Local EventSource double: jsdom has none. Tests drive messages and state by hand.
class FakeEventSource {
  static CONNECTING = 0;
  static OPEN = 1;
  static CLOSED = 2;
  static instances = [];

  constructor(url, options) {
    this.url = url;
    this.options = options;
    this.readyState = FakeEventSource.OPEN;
    this.onmessage = null;
    this.onerror = null;
    this.closed = false;
    FakeEventSource.instances.push(this);
  }

  close() {
    this.closed = true;
    this.readyState = FakeEventSource.CLOSED;
  }

  emit(data) {
    this.onmessage({ data: JSON.stringify(data) });
  }

  // Browser behaviour: the stream dropped and is retrying on its own.
  dropAndRetry() {
    this.readyState = FakeEventSource.CONNECTING;
    this.onerror({});
  }

  // Browser behaviour: the stream is permanently closed.
  failPermanently() {
    this.readyState = FakeEventSource.CLOSED;
    this.onerror({});
  }
}

const originalEventSource = global.EventSource;

beforeEach(() => {
  FakeEventSource.instances = [];
  global.EventSource = FakeEventSource;
});

afterEach(() => {
  global.EventSource = originalEventSource;
});

function renderRoom(props = {}) {
  const onAdmitted = props.onAdmitted || jest.fn();
  const onLeft = props.onLeft || jest.fn();
  render(<WaitingRoom eventId="e1" onAdmitted={onAdmitted} onLeft={onLeft} />);
  return { es: FakeEventSource.instances[0], onAdmitted, onLeft };
}

test('connects to the event queue stream with credentials', () => {
  const { es } = renderRoom();
  expect(es.url).toMatch(/\/api\/events\/e1\/queue\/stream$/);
  expect(es.options).toEqual({ withCredentials: true });
  expect(screen.getByText('Loading queue status...')).toBeInTheDocument();
});

test('shows the last message received: position follows the canonical status after a reconnect', () => {
  const { es } = renderRoom();

  act(() => es.emit({ status: 'WAITING', position: 5, totalAhead: 4 }));
  expect(screen.getByText('#5')).toBeInTheDocument();
  expect(screen.getByText('4 people ahead of you')).toBeInTheDocument();

  // Connection drops and the browser reconnects; the first message after
  // reconnect is the canonical status and replaces what was shown before.
  act(() => es.dropAndRetry());
  act(() => es.emit({ status: 'WAITING', position: 2, totalAhead: 1 }));

  expect(screen.queryByText('#5')).not.toBeInTheDocument();
  expect(screen.getByText('#2')).toBeInTheDocument();
  expect(screen.getByText('1 person ahead of you')).toBeInTheDocument();
});

test('shows no error while the stream is reconnecting (not CLOSED) and keeps the last status', () => {
  const { es } = renderRoom();
  act(() => es.emit({ status: 'WAITING', position: 3, totalAhead: 2 }));

  act(() => es.dropAndRetry());

  expect(screen.queryByText(/lost connection/i)).not.toBeInTheDocument();
  expect(screen.getByText('#3')).toBeInTheDocument();
});

test('shows an error only when the stream is CLOSED', () => {
  const { es } = renderRoom();
  act(() => es.emit({ status: 'WAITING', position: 3, totalAhead: 2 }));

  act(() => es.failPermanently());

  expect(
    screen.getByText('Lost connection to queue. Please refresh the page.')
  ).toBeInTheDocument();
  expect(screen.queryByText('#3')).not.toBeInTheDocument();
});

test('calls onAdmitted with expiresAt when the reconnected status is ADMITTED', () => {
  const { es, onAdmitted } = renderRoom();
  act(() => es.emit({ status: 'WAITING', position: 1, totalAhead: 0 }));
  expect(onAdmitted).not.toHaveBeenCalled();

  act(() => es.dropAndRetry());
  act(() => es.emit({ status: 'ADMITTED', expiresAt: '2030-01-01T00:00:00Z' }));

  expect(onAdmitted).toHaveBeenCalledTimes(1);
  expect(onAdmitted).toHaveBeenCalledWith('2030-01-01T00:00:00Z');
});

test('closes the stream on unmount', () => {
  const onAdmitted = jest.fn();
  const onLeft = jest.fn();
  const { unmount } = render(
    <WaitingRoom eventId="e1" onAdmitted={onAdmitted} onLeft={onLeft} />
  );
  const es = FakeEventSource.instances[0];
  unmount();
  expect(es.closed).toBe(true);
});
