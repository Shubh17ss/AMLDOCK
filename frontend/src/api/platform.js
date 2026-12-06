import { apiClient } from './client.js';

/** The platform console's overview — AMLDOCK as a whole. ROOT only. */
export async function getPlatformOverview() {
  const { data } = await apiClient.get('/platform/overview');
  return data;
}
