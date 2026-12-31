import axios from 'axios';
import { apiClient } from './client.js';
import { path } from './path.js';

// Staff vetting: the checklist, note and documents a reporting entity keeps on one of its people.
// Every call takes the row the user list was opened on, `{ userId, firmId, membershipId }`, with
// the same meaning as in api/users.js. All of a person's rows in one entity share one record.

const params = ({ firmId, membershipId }) => ({
  firmId: firmId ?? undefined, membershipId: membershipId ?? undefined,
});

export async function getUserVetting(subject) {
  const { data } = await apiClient.get(path`/users/${subject.userId}/vetting`, { params: params(subject) });
  return data;
}

/** Saves the whole checklist and note. Refused (409) if they changed since `payload.version`. */
export async function saveUserVetting(subject, payload) {
  const { data } = await apiClient.put(path`/users/${subject.userId}/vetting`, payload, {
    params: params(subject),
  });
  return data;
}

/** Attach one file: presign → PUT the bytes to S3 → confirm. Any file type. */
export async function uploadVettingDocument(subject, file, onProgress) {
  const { data: presigned } = await apiClient.post(
    path`/users/${subject.userId}/vetting/documents/upload-url`,
    { filename: file.name, contentType: file.type || 'application/octet-stream', sizeBytes: file.size },
    { params: params(subject) },
  );

  // Bare axios for S3 — apiClient's cookie/refresh interceptors would break the signed PUT.
  await axios.put(presigned.uploadUrl, file, {
    headers: { 'Content-Type': presigned.requiredContentType },
    onUploadProgress: (evt) => {
      if (!evt.total) return;
      onProgress?.(Math.round((evt.loaded / evt.total) * 100));
    },
  });

  const { data } = await apiClient.post(
    path`/users/${subject.userId}/vetting/documents/${presigned.documentId}/confirm`,
    null,
    { params: params(subject) },
  );
  return data;
}

export async function fetchVettingDocumentUrl(subject, documentId) {
  const { data } = await apiClient.get(
    path`/users/${subject.userId}/vetting/documents/${documentId}/download-url`,
    { params: params(subject) },
  );
  return data;
}

export async function deleteVettingDocument(subject, documentId) {
  await apiClient.delete(path`/users/${subject.userId}/vetting/documents/${documentId}`, {
    params: params(subject),
  });
}
