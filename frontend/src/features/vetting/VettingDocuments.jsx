import { useRef, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import {
  Alert, Box, Button, IconButton, LinearProgress, Paper, Stack, Tooltip, Typography,
} from '@mui/material';
import UploadFileIcon from '@mui/icons-material/UploadFile';
import DownloadIcon from '@mui/icons-material/FileDownloadOutlined';
import DeleteOutlineIcon from '@mui/icons-material/DeleteOutline';
import {
  deleteVettingDocument, fetchVettingDocumentUrl, uploadVettingDocument,
} from '../../api/userVetting.js';
import { useToast } from '../../components/ToastProvider.jsx';
import { formatBytes, formatDateTime } from '../../utils/formatters.js';
import { tokens } from '../../theme/theme.js';

// Matches the server cap (S3_MAX_BYTES default) and DocumentUploader.jsx.
const MAX_BYTES = 25 * 1024 * 1024;

/**
 * The documents behind someone's vetting. Files are attached and removed as they are picked, not
 * with the dialog's Save. Outcomes are toasts, so they are still seen if the dialog closes first.
 *
 * `subject` is the user row, as api/userVetting.js takes it; `queryKey` is the record's.
 */
export function VettingDocuments({ subject, queryKey, documents }) {
  const qc = useQueryClient();
  const { showToast } = useToast();
  const inputRef = useRef(null);
  const [error, setError] = useState(null);
  const [progress, setProgress] = useState(null); // { name, percent }

  const uploadMut = useMutation({
    mutationFn: async (picked) => {
      // One at a time, so the progress shown means something.
      for (const file of picked) {
        setProgress({ name: file.name, percent: 0 });
        await uploadVettingDocument(subject, file, (percent) => setProgress({ name: file.name, percent }));
      }
    },
    onSuccess: (_, picked) => showToast({
      severity: 'success',
      message: picked.length === 1 ? 'Document uploaded' : `${picked.length} documents uploaded`,
    }),
    onError: (e) => showToast({
      severity: 'error', message: e.response?.data?.message || 'Upload failed. Try again.',
    }),
    onSettled: () => {
      setProgress(null);
      // On failure too: files before the one that failed did go up.
      return qc.invalidateQueries({ queryKey });
    },
  });

  const deleteMut = useMutation({
    mutationFn: (d) => deleteVettingDocument(subject, d.id),
    onError: (e) => showToast({
      severity: 'error', message: e.response?.data?.message || 'Could not remove the document.',
    }),
    onSettled: () => qc.invalidateQueries({ queryKey }),
  });

  const pick = (e) => {
    const picked = Array.from(e.target.files ?? []);
    e.target.value = '';
    if (picked.length === 0) return;
    const tooBig = picked.find((f) => f.size > MAX_BYTES);
    if (tooBig) {
      setError(`${tooBig.name} exceeds the ${formatBytes(MAX_BYTES)} limit.`);
      return;
    }
    setError(null);
    uploadMut.mutate(picked);
  };

  const download = async (d) => {
    try {
      const { downloadUrl } = await fetchVettingDocumentUrl(subject, d.id);
      window.open(downloadUrl, '_blank', 'noopener');
    } catch {
      showToast({ severity: 'error', message: 'Could not get a download link. Try again.' });
    }
  };

  return (
    <Stack spacing={2}>
      <Stack direction="row" spacing={2} alignItems="center" flexWrap="wrap" useFlexGap>
        <input ref={inputRef} type="file" hidden multiple onChange={pick} />
        <Button type="button" variant="contained" size="small" startIcon={<UploadFileIcon />}
                disabled={uploadMut.isPending} onClick={() => inputRef.current?.click()}>
          {uploadMut.isPending ? 'Uploading…' : 'Upload document'}
        </Button>
        <Typography sx={{ fontSize: '0.8rem', color: tokens.muted }}>
          Any file type, up to {formatBytes(MAX_BYTES)} each. Saved as soon as it uploads.
        </Typography>
      </Stack>

      {progress && (
        <Box>
          <LinearProgress variant="determinate" value={progress.percent} sx={{ borderRadius: 999, height: 6 }} />
          <Typography sx={{ mt: 0.5, fontSize: '0.72rem', color: tokens.muted }}>
            Uploading {progress.name}… {progress.percent}%
          </Typography>
        </Box>
      )}
      {error && <Alert severity="error" onClose={() => setError(null)}>{error}</Alert>}

      {documents.length === 0 && !progress && (
        <Typography variant="body2" sx={{ color: tokens.muted }}>No documents attached yet.</Typography>
      )}
      {documents.length > 0 && (
        <Stack spacing={1}>
          {documents.map((d) => (
            <Paper key={d.id} variant="outlined"
                   sx={{ px: 1.5, py: 1, display: 'flex', alignItems: 'center', gap: 1 }}>
              <Box sx={{ flex: 1, minWidth: 0 }}>
                <Typography noWrap title={d.originalFilename} sx={{ fontSize: '0.85rem', color: tokens.ink }}>
                  {d.originalFilename}
                </Typography>
                <Typography sx={{ fontSize: '0.72rem', color: tokens.muted }}>
                  {[formatBytes(d.sizeBytes), d.uploadedByName, formatDateTime(d.createdAt)]
                    .filter(Boolean).join(' · ')}
                </Typography>
              </Box>
              <Tooltip title="Download">
                <IconButton size="small" aria-label={`Download ${d.originalFilename}`} onClick={() => download(d)}>
                  <DownloadIcon fontSize="small" />
                </IconButton>
              </Tooltip>
              <Tooltip title="Remove">
                <span>
                  <IconButton size="small" color="error" aria-label={`Remove ${d.originalFilename}`}
                              disabled={deleteMut.isPending}
                              onClick={() => {
                                if (window.confirm(`Remove ${d.originalFilename}? This cannot be undone.`)) {
                                  deleteMut.mutate(d);
                                }
                              }}>
                    <DeleteOutlineIcon fontSize="small" />
                  </IconButton>
                </span>
              </Tooltip>
            </Paper>
          ))}
        </Stack>
      )}
    </Stack>
  );
}
