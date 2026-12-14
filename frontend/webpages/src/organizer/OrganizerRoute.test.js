import React from 'react';
import { render, screen } from '@testing-library/react';
import { MemoryRouter, Routes, Route } from 'react-router-dom';
import OrganizerRoute from './OrganizerRoute';
import { AuthContext } from '../auth/AuthContext';
import api from '../api/client';

jest.mock('../api/client', () => ({
  __esModule: true,
  default: {
    get: jest.fn(),
  },
}));

function makeAuth(overrides = {}) {
  return {
    user: null,
    isLoading: false,
    sessionExpired: false,
    clearSessionExpired: jest.fn(),
    login: jest.fn(),
    logout: jest.fn(),
    refreshUser: jest.fn(),
    ...overrides,
  };
}

const signedIn = { userId: '1', email: 'a@b.com', role: 'USER' };

function renderOrganizer(authValue, initialPath = '/organizer/events') {
  return render(
    <MemoryRouter initialEntries={[initialPath]}>
      <AuthContext.Provider value={authValue}>
        <Routes>
          <Route element={<OrganizerRoute />}>
            <Route path="/organizer/events" element={<div>Organizer Events</div>} />
            <Route path="/organizer/onboarding" element={<div>Onboarding Page</div>} />
          </Route>
          <Route path="/login" element={<div>Login Page</div>} />
        </Routes>
      </AuthContext.Provider>
    </MemoryRouter>
  );
}

beforeEach(() => {
  window.localStorage.clear();
  api.get.mockReset();
});

test('shows loading indicator while auth is initializing', () => {
  renderOrganizer(makeAuth({ isLoading: true }));
  expect(screen.getByText('Loading…')).toBeInTheDocument();
  expect(api.get).not.toHaveBeenCalled();
});

test('redirects to /login when there is no user', () => {
  renderOrganizer(makeAuth({ user: null }));
  expect(screen.getByText('Login Page')).toBeInTheDocument();
  expect(screen.queryByText('Organizer Events')).not.toBeInTheDocument();
  expect(api.get).not.toHaveBeenCalled();
});

test('shows organization loading indicator while organizations are fetched', () => {
  api.get.mockReturnValue(new Promise(() => {}));
  renderOrganizer(makeAuth({ user: signedIn }));
  expect(screen.getByText('Loading organization…')).toBeInTheDocument();
  expect(api.get).toHaveBeenCalledWith('/api/organizations/mine');
});

test('redirects to /organizer/onboarding when the user has no organizations', async () => {
  api.get.mockResolvedValue([]);
  renderOrganizer(makeAuth({ user: signedIn }));
  expect(await screen.findByText('Onboarding Page')).toBeInTheDocument();
  expect(screen.queryByText('Organizer Events')).not.toBeInTheDocument();
  expect(api.get).toHaveBeenCalledWith('/api/organizations/mine');
});

test('stays on /organizer/onboarding without redirecting when there are no organizations', async () => {
  api.get.mockResolvedValue([]);
  renderOrganizer(makeAuth({ user: signedIn }), '/organizer/onboarding');
  expect(await screen.findByText('Onboarding Page')).toBeInTheDocument();
  expect(screen.queryByText('Loading organization…')).not.toBeInTheDocument();
  expect(screen.queryByText('Organizer Events')).not.toBeInTheDocument();
});

test('renders the outlet when the user has an organization', async () => {
  api.get.mockResolvedValue([{ id: 'org-1', name: 'Test Org' }]);
  renderOrganizer(makeAuth({ user: signedIn }));
  expect(await screen.findByText('Organizer Events')).toBeInTheDocument();
  expect(screen.queryByText('Onboarding Page')).not.toBeInTheDocument();
  expect(screen.queryByText('Login Page')).not.toBeInTheDocument();
});
