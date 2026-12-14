import React from 'react';
import { renderHook, waitFor } from '@testing-library/react';
import { OrganizationProvider, useOrganization } from './useOrganization';
import api from '../api/client';

jest.mock('../api/client', () => ({
  get: jest.fn(),
  post: jest.fn(),
  put: jest.fn(),
  delete: jest.fn(),
}));

const KEY = 'fairtix.selectedOrgId';

const orgA = { id: 'org-a', name: 'Org A' };
const orgB = { id: 'org-b', name: 'Org B' };

const wrapper = ({ children }) => <OrganizationProvider>{children}</OrganizationProvider>;

describe('OrganizationProvider / useOrganization', () => {
  beforeEach(() => {
    localStorage.clear();
    api.get.mockReset();
  });

  afterEach(() => {
    localStorage.clear();
  });

  it('keeps a stored selection that is still in the user organizations', async () => {
    localStorage.setItem(KEY, JSON.stringify('org-b'));
    api.get.mockResolvedValue([orgA, orgB]);

    const { result } = renderHook(() => useOrganization(), { wrapper });

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(api.get).toHaveBeenCalledWith('/api/organizations/mine');
    expect(result.current.orgs).toEqual([orgA, orgB]);
    expect(result.current.selectedId).toBe('org-b');
    expect(result.current.current).toEqual(orgB);
    expect(result.current.error).toBeNull();
  });

  it('replaces a stale stored id with the first organization', async () => {
    localStorage.setItem(KEY, JSON.stringify('org-gone'));
    api.get.mockResolvedValue([orgA, orgB]);

    const { result } = renderHook(() => useOrganization(), { wrapper });

    await waitFor(() => expect(result.current.selectedId).toBe('org-a'));
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.current).toEqual(orgA);
    expect(JSON.parse(localStorage.getItem(KEY))).toBe('org-a');
  });

  it('selects the first organization when nothing is stored', async () => {
    api.get.mockResolvedValue([orgA, orgB]);

    const { result } = renderHook(() => useOrganization(), { wrapper });

    await waitFor(() => expect(result.current.selectedId).toBe('org-a'));
    expect(result.current.current).toEqual(orgA);
  });

  it('gives a null current organization when the list is empty', async () => {
    localStorage.setItem(KEY, JSON.stringify('org-gone'));
    api.get.mockResolvedValue([]);

    const { result } = renderHook(() => useOrganization(), { wrapper });

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.orgs).toEqual([]);
    expect(result.current.current).toBeNull();
    expect(result.current.selectedId).toBeNull();
    expect(result.current.error).toBeNull();
  });

  it('sets error and leaves orgs empty when the API call fails', async () => {
    const failure = new Error('network down');
    api.get.mockRejectedValue(failure);

    const { result } = renderHook(() => useOrganization(), { wrapper });

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.error).toBe(failure);
    expect(result.current.orgs).toEqual([]);
    expect(result.current.current).toBeNull();
  });

  it('throws when used outside OrganizationProvider', () => {
    const errorSpy = jest.spyOn(console, 'error').mockImplementation(() => {});
    try {
      expect(() => renderHook(() => useOrganization())).toThrow(
        'must be used inside OrganizationProvider'
      );
    } finally {
      errorSpy.mockRestore();
    }
  });
});
