import { fetchCurrentUser } from './tokenUtils';

const USER = { userId: 'u1', email: 'user@test.com', role: 'USER', emailVerified: true };

function mockResponse(status, body) {
  return Promise.resolve({
    ok: status >= 200 && status < 300,
    status,
    json: () => Promise.resolve(body),
  });
}

const calledPaths = () => global.fetch.mock.calls.map(([url]) => url);

let expiredListener;

beforeEach(() => {
  global.fetch = jest.fn();
  expiredListener = jest.fn();
  window.addEventListener('auth:session-expired', expiredListener);
});

afterEach(() => {
  window.removeEventListener('auth:session-expired', expiredListener);
});

test('returns the user when the access cookie is valid, without a refresh', async () => {
  global.fetch.mockReturnValueOnce(mockResponse(200, USER));

  await expect(fetchCurrentUser()).resolves.toEqual(USER);
  expect(calledPaths()).toEqual(['/auth/me']);
});

test('an expired access cookie is refreshed once, then /auth/me is retried', async () => {
  global.fetch
    .mockReturnValueOnce(mockResponse(401, {}))   // access cookie expired
    .mockReturnValueOnce(mockResponse(200, USER)) // refresh succeeds
    .mockReturnValueOnce(mockResponse(200, USER)); // retry

  await expect(fetchCurrentUser()).resolves.toEqual(USER);
  expect(calledPaths()).toEqual(['/auth/me', '/auth/refresh', '/auth/me']);
  expect(global.fetch.mock.calls[1][1]).toMatchObject({ method: 'POST', credentials: 'include' });
});

test('a 403 is treated like a 401, as the api client does', async () => {
  global.fetch
    .mockReturnValueOnce(mockResponse(403, {}))
    .mockReturnValueOnce(mockResponse(200, USER))
    .mockReturnValueOnce(mockResponse(200, USER));

  await expect(fetchCurrentUser()).resolves.toEqual(USER);
  expect(calledPaths()).toEqual(['/auth/me', '/auth/refresh', '/auth/me']);
});

test('a refresh network error gives null', async () => {
  global.fetch
    .mockReturnValueOnce(mockResponse(401, {}))
    .mockReturnValueOnce(Promise.reject(new Error('offline')));

  await expect(fetchCurrentUser()).resolves.toBeNull();
});

test('a signed-out visitor gets null and no session-expired event', async () => {
  global.fetch
    .mockReturnValueOnce(mockResponse(401, {}))  // no access cookie
    .mockReturnValueOnce(mockResponse(401, {})); // no refresh cookie

  await expect(fetchCurrentUser()).resolves.toBeNull();
  expect(calledPaths()).toEqual(['/auth/me', '/auth/refresh']);
  expect(expiredListener).not.toHaveBeenCalled();
});

test('a 401 on the retry gives null instead of refreshing again', async () => {
  global.fetch
    .mockReturnValueOnce(mockResponse(401, {}))
    .mockReturnValueOnce(mockResponse(200, USER))
    .mockReturnValueOnce(mockResponse(401, {}));

  await expect(fetchCurrentUser()).resolves.toBeNull();
  expect(calledPaths()).toEqual(['/auth/me', '/auth/refresh', '/auth/me']);
});

test('two concurrent loads share one refresh, since refresh rotates the token', async () => {
  let finishRefresh;
  global.fetch.mockImplementation((url) => {
    if (url === '/auth/refresh') {
      return new Promise((resolve) => { finishRefresh = () => resolve({ ok: true, status: 200 }); });
    }
    return mockResponse(global.fetch.mock.calls.filter(([u]) => u === '/auth/refresh').length ? 200 : 401, USER);
  });

  const first = fetchCurrentUser();
  const second = fetchCurrentUser();
  await new Promise((resolve) => setTimeout(resolve, 0));
  finishRefresh();

  await expect(Promise.all([first, second])).resolves.toEqual([USER, USER]);
  expect(calledPaths().filter((p) => p === '/auth/refresh')).toHaveLength(1);
});

test('other failures give null without a refresh', async () => {
  global.fetch.mockReturnValueOnce(mockResponse(500, {}));

  await expect(fetchCurrentUser()).resolves.toBeNull();
  expect(calledPaths()).toEqual(['/auth/me']);
});

test('a network error gives null', async () => {
  global.fetch.mockReturnValueOnce(Promise.reject(new Error('offline')));

  await expect(fetchCurrentUser()).resolves.toBeNull();
});
