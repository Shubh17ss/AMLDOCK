import { useId, useState } from 'react';
import { Box, Button, ButtonBase, Chip, Collapse, Stack, Typography } from '@mui/material';
import PictureAsPdfOutlinedIcon from '@mui/icons-material/PictureAsPdfOutlined';
import ImageOutlinedIcon from '@mui/icons-material/ImageOutlined';
import GraphicEqIcon from '@mui/icons-material/GraphicEq';
import InsertDriveFileOutlinedIcon from '@mui/icons-material/InsertDriveFileOutlined';
import ExpandMoreIcon from '@mui/icons-material/ExpandMore';
import DownloadIcon from '@mui/icons-material/Download';
import VisibilityOutlinedIcon from '@mui/icons-material/VisibilityOutlined';
import DriveFileMoveOutlinedIcon from '@mui/icons-material/DriveFileMoveOutlined';
import { documentTypeLabel } from '../../api/documents.js';
import { formatBytes, formatDateTime } from '../../utils/formatters.js';
import { tokens, fonts } from '../../theme/theme.js';

/** The glyph says what kind of file it is; the type label in the body says what it is for. */
function FileGlyph({ contentType }) {
  const sx = { fontSize: 20, color: tokens.blue };
  if (contentType === 'application/pdf') return <PictureAsPdfOutlinedIcon sx={sx} />;
  if (contentType?.startsWith('image/')) return <ImageOutlinedIcon sx={sx} />;
  if (contentType?.startsWith('audio/')) return <GraphicEqIcon sx={sx} />;
  return <InsertDriveFileOutlinedIcon sx={sx} />;
}

/** "Today, 11:42 am", "Yesterday, 4:05 pm", or "3 Dec 2026, 2:05 pm". */
function formatDayTime(iso) {
  if (!iso) return null;
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return null;
  const time = d.toLocaleTimeString('en-NZ', { hour: 'numeric', minute: '2-digit', hour12: true });
  const startOf = (x) => new Date(x.getFullYear(), x.getMonth(), x.getDate()).getTime();
  const days = Math.round((startOf(new Date()) - startOf(d)) / 86_400_000);
  if (days === 0) return `Today, ${time}`;
  if (days === 1) return `Yesterday, ${time}`;
  const date = d.toLocaleDateString('en-NZ', { day: 'numeric', month: 'short', year: 'numeric' });
  return `${date}, ${time}`;
}

const sideLabel = (side) => (side === 'BACK' ? 'back' : 'front');

/**
 * One attached document. The header answers "what is it, and when did it arrive"; everything
 * else — what it was filed as, who added it, and what can be done with it — opens below.
 *
 * @param onView   null when a browser can't show this kind of file
 * @param onMove   null when this document cannot be moved from here
 * @param onDelete null when this viewer may not delete it
 */
export function DocumentCard({ doc, onDownload, onView = null, onMove = null, onDelete = null, deleting = false }) {
  const [open, setOpen] = useState(false);
  const bodyId = useId();

  const details = [
    ['Type', documentTypeLabel(doc.documentType)],
    ['Size', formatBytes(doc.sizeBytes)],
    // Through a link the uploader on record is whoever made the link, not whoever sent the file.
    ['Uploaded by', doc.receivedByLink
      ? `Customer, via link from ${doc.uploadedByName || doc.uploadedByEmail || 'a former user'}`
      : doc.uploadedByName || doc.uploadedByEmail || '—'],
    ['Uploaded', formatDateTime(doc.createdAt) ?? '—'],
    ...(doc.idSide ? [['Side', doc.idSide === 'BACK' ? 'Back' : 'Front']] : []),
  ];

  return (
    <Box
      sx={{
        containerType: 'inline-size',
        border: '1px solid',
        borderColor: open ? `color-mix(in srgb, ${tokens.blue} 35%, transparent)` : tokens.hairline,
        borderRadius: '14px',
        bgcolor: 'background.paper',
        transition: 'border-color 160ms ease',
        '&:hover': { borderColor: open ? undefined : tokens.hairline2 },
      }}
    >
      <ButtonBase
        onClick={() => setOpen((o) => !o)}
        aria-expanded={open}
        aria-controls={bodyId}
        focusRipple
        sx={{
          width: '100%', textAlign: 'left', borderRadius: '14px',
          display: 'flex', alignItems: 'center', gap: 1.75, px: 2, py: 1.5,
          '&.Mui-focusVisible': { outline: `2px solid ${tokens.blue}`, outlineOffset: 2 },
        }}
      >
        <Box sx={{
          width: 40, height: 40, borderRadius: '50%', flexShrink: 0,
          display: 'grid', placeItems: 'center', bgcolor: tokens.blueWash,
        }}>
          <FileGlyph contentType={doc.contentType} />
        </Box>

        <Box sx={{ minWidth: 0, flex: 1 }}>
          <Typography sx={{ fontFamily: fonts.body, fontSize: '0.75rem', color: tokens.muted, lineHeight: 1.4 }}>
            {formatDayTime(doc.createdAt) ?? 'Upload time unknown'}
          </Typography>
          <Stack direction="row" spacing={1} alignItems="center" sx={{ minWidth: 0 }}>
            <Typography
              title={doc.originalFilename}
              sx={{
                fontFamily: fonts.display, fontSize: '0.95rem', fontWeight: 600, color: tokens.ink,
                overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', minWidth: 0,
              }}
            >
              {doc.originalFilename}
            </Typography>
            {doc.idSide && (
              <Chip size="small" variant="outlined" label={sideLabel(doc.idSide)}
                    sx={{ height: 20, fontSize: '0.68rem', flexShrink: 0 }} />
            )}
          </Stack>
        </Box>

        <Stack direction="row" alignItems="center" spacing={0.5} sx={{ color: tokens.muted, flexShrink: 0, alignSelf: 'flex-end' }}>
          <Typography
            component="span"
            sx={{
              fontSize: '0.82rem',
              '@container (max-width: 380px)': { display: 'none' },
            }}
          >
            Details
          </Typography>
          <ExpandMoreIcon
            fontSize="small"
            sx={{
              transform: open ? 'rotate(180deg)' : 'none',
              transition: 'transform 180ms cubic-bezier(0.32, 0.72, 0, 1)',
              '@media (prefers-reduced-motion: reduce)': { transition: 'none' },
            }}
          />
        </Stack>
      </ButtonBase>

      <Collapse in={open} timeout={{ enter: 200, exit: 150 }} unmountOnExit>
        <Box id={bodyId} sx={{ px: 2, pb: 2, pl: { xs: 2, sm: 9 } }}>
          <Box sx={{ borderTop: `1px solid ${tokens.hairline}`, pt: 1.75 }}>
            <Box
              component="dl"
              sx={{
                m: 0, display: 'grid', columnGap: 2, rowGap: 0.75,
                gridTemplateColumns: '110px minmax(0, 1fr)',
                '@container (max-width: 320px)': { gridTemplateColumns: '1fr', rowGap: 0.25 },
              }}
            >
              {details.map(([term, value]) => (
                <Box key={term} sx={{ display: 'contents' }}>
                  <Box component="dt" sx={{ fontSize: '0.78rem', color: tokens.muted }}>{term}</Box>
                  <Box component="dd" sx={{ m: 0, fontSize: '0.85rem', color: tokens.ink, overflowWrap: 'anywhere' }}>
                    {value}
                  </Box>
                </Box>
              ))}
            </Box>

            <Stack direction="row" spacing={1} alignItems="center" sx={{ mt: 2, flexWrap: 'wrap', rowGap: 1 }}>
              {onView && (
                <Button size="small" variant="outlined" startIcon={<VisibilityOutlinedIcon />} onClick={onView}>
                  View
                </Button>
              )}
              <Button size="small" variant="outlined" startIcon={<DownloadIcon />} onClick={onDownload}>
                Download
              </Button>
              {onMove && (
                <Button size="small" startIcon={<DriveFileMoveOutlinedIcon />} onClick={onMove}>
                  Move…
                </Button>
              )}
              {onDelete && (
                <Button
                  size="small"
                  onClick={onDelete}
                  disabled={deleting}
                  sx={{ ml: 'auto !important', color: tokens.rejected }}
                >
                  Delete
                </Button>
              )}
            </Stack>
          </Box>
        </Box>
      </Collapse>
    </Box>
  );
}
