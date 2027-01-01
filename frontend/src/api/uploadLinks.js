import axios from 'axios';
import { apiClient } from './client.js';
import { path } from './path.js';

/* ---------- Staff: a deal's customer upload link ---------- */

/** `{ canCreate, maxFiles, ttlMinutes, link }`. `link` is the latest one, or null. */
export async function getUploadLink(dealId) {
  const { data } = await apiClient.get(path`/deals/${dealId}/upload-link`);
  return data;
}

export async function createUploadLink(dealId) {
  const { data } = await apiClient.post(path`/deals/${dealId}/upload-link`);
  return data;
}

export async function stopUploadLink(dealId, linkId) {
  const { data } = await apiClient.delete(path`/deals/${dealId}/upload-link/${linkId}`);
  return data;
}

/** Each link can be emailed once. */
export async function emailUploadLink(dealId, linkId, email) {
  const { data } = await apiClient.post(path`/deals/${dealId}/upload-link/${linkId}/email`, { email });
  return data;
}

/* ---------- Customer: the page the link opens ---------- */

const API_BASE = import.meta.env.VITE_API_BASE || '/api';

/** An answer from the server, as opposed to no answer at all (which has no `status`). */
export class GuestUploadError extends Error {
  constructor(message, status) {
    super(message);
    this.status = status;
  }
}

/**
 * Not through apiClient: a customer has no session, so nothing here should send cookies or try to
 * refresh one. The link's secret goes in the Authorization header, which proxies keep out of their
 * logs; an address they would write down.
 */
async function guestCall(token, url, body) {
  let res;
  try {
    res = await fetch(`${API_BASE}/public/upload-link${url}`, {
      method: body === undefined ? 'GET' : 'POST',
      credentials: 'omit',
      cache: 'no-store',
      headers: {
        Authorization: `UploadLink ${token}`,
        'ngrok-skip-browser-warning': 'true',
        ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
      },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch {
    throw new GuestUploadError('No connection. Check your internet and try again.');
  }
  const data = await res.json().catch(() => null);
  if (!res.ok) {
    const detail = data?.fieldErrors?.[0]?.message;
    throw new GuestUploadError(detail || data?.message || 'Something went wrong. Try again.', res.status);
  }
  return data;
}

export const getGuestLink = (token) => guestCall(token, '');

export const startGuestUpload = (token, file) =>
  guestCall(token, '/files', { filename: file.name, sizeBytes: file.size });

export const confirmGuestUpload = (token, fileId) => guestCall(token, path`/files/${fileId}/confirm`, {});

/** The bytes go straight to storage, with the type the server chose: it is part of the signature. */
export async function sendGuestFile(upload, file, onPercent) {
  try {
    await axios.put(upload.uploadUrl, file, {
      headers: { 'Content-Type': upload.requiredContentType },
      onUploadProgress: (e) => { if (e.total) onPercent(Math.round((e.loaded / e.total) * 100)); },
    });
  } catch {
    throw new GuestUploadError('This file didn’t get through. Try it again.');
  }
}
