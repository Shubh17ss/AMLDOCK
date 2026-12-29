import { apiClient } from './client.js';
import { path } from './path.js';

// "Report issue !" in the app's top bar, and Platform Console › Issues. Anyone signed in reports;
// listing and resolving are ROOT's.

export async function reportIssue({ description, pagePath }) {
  const { data } = await apiClient.post('/platform-issues', { description, pagePath });
  return data;
}

export async function listIssues() {
  const { data } = await apiClient.get('/platform-issues');
  return data;
}

export async function resolveIssue(id) {
  await apiClient.post(path`/platform-issues/${id}/resolve`);
}
