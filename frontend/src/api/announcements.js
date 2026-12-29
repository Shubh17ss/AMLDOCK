import { apiClient } from './client.js';
import { path } from './path.js';

// Platform Console › Notify (ROOT sends and manages), and the banner every signed-in user sees.

export async function createAnnouncement({ title, message, bannerUntil }) {
  const { data } = await apiClient.post('/announcements', { title, message, bannerUntil: bannerUntil || null });
  return data;
}

export async function listAnnouncements() {
  const { data } = await apiClient.get('/announcements');
  return data;
}

export async function announcementAudienceCount() {
  const { data } = await apiClient.get('/announcements/audience-count');
  return data.activeUsers;
}

export async function endAnnouncementBanner(id) {
  await apiClient.post(path`/announcements/${id}/end-banner`);
}

export async function activeAnnouncements() {
  const { data } = await apiClient.get('/announcements/active');
  return data;
}

export async function dismissAnnouncement(id) {
  await apiClient.post(path`/announcements/${id}/dismiss`);
}
