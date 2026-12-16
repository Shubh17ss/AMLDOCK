import { useEffect, useRef, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Alert, Box, Button, Dialog, DialogActions, DialogContent, DialogTitle,
  FormControl, InputLabel, Link, MenuItem, Paper, Select, Stack, Tab, Table, TableBody,
  TableCell, TableContainer, TableHead, TableRow, Tabs, TextField, Typography,
} from '@mui/material';
import { bulkCreateUsers, createUser, findEmailMatches } from '../api/users.js';
import { formatDate } from '../utils/formatters.js';
import { listBranches, listFirms } from '../api/firms.js';
import { useFirmRef } from '../hooks/useFirmRef.js';
import { emailFieldProps, isBadEmail, isValidEmail } from '../utils/email.js';
import { creatableRoles, requiresFirm, requiresBranch, roleLabel } from '../auth/roles.js';
import { MAX_BULK_USERS, downloadUserTemplate, parseUserWorkbook } from '../utils/userImportExcel.js';
import { useToast } from './ToastProvider.jsx';
import { tokens } from '../theme/theme.js';

/**
 * Add-user dialog with two modes:
 *   - "Manual"       → the single-user form, scoped to the importer's privileges.
 *   - "Upload Excel" → bulk import, whenever there is a firm to import into: the screen's firm
 *                      (the scope on Settings › Users, the entity on a firm page), or the
 *                      creator's own.
 * Same props/usage as before, so the call sites are unchanged.
 */
export function CreateUserDialog({ open, onClose, currentUser, lockedFirmId, lockedFirm, lockedBranch }) {
  const importFirmId = lockedFirm?.id ?? lockedFirmId
    ?? (currentUser?.role !== 'ROOT' ? currentUser?.realEstateFirmId : null) ?? null;
  const bulkAvailable = importFirmId != null && creatableRoles(currentUser?.role).length > 0;
  const [mode, setMode] = useState('manual');

  useEffect(() => { if (open) setMode('manual'); }, [open]);

  return (
    <Dialog open={open} onClose={onClose} maxWidth={mode === 'excel' ? 'md' : 'sm'} fullWidth>
      <DialogTitle sx={{ pb: bulkAvailable ? 1 : 2 }}>New user</DialogTitle>
      {bulkAvailable && (
        <Tabs value={mode} onChange={(_, v) => setMode(v)} sx={{ px: 3 }}>
          <Tab label="Manual" value="manual" />
          <Tab label="Upload Excel" value="excel" />
        </Tabs>
      )}
      {mode === 'manual'
        ? <ManualUserForm open={open} onClose={onClose} currentUser={currentUser}
                          lockedFirmId={lockedFirmId} lockedFirm={lockedFirm} lockedBranch={lockedBranch} />
        : <ExcelUserImport onClose={onClose} currentUser={currentUser} firmId={importFirmId}
                           lockedBranch={lockedBranch} />}
    </Dialog>
  );
}

/**
 * Single-user form scoped to the logged-in user's privileges (ROOT and level 1 only):
 *   - role options = roles they may create (every role but ROOT)
 *   - ROOT picks the firm; firm-level creators are pinned to their own firm
 *   - branch picker appears for branch roles, unless the scope already fixes the branch
 */
function ManualUserForm({ open, onClose, currentUser, lockedFirmId, lockedFirm, lockedBranch }) {
  const qc = useQueryClient();
  const { showToast } = useToast();
  const creatorRole = currentUser?.role;
  const allowedRoles = creatableRoles(creatorRole);
  const isRoot = creatorRole === 'ROOT';
  // Firm/branch come from the selected scope (Settings › Users follows the scope selector):
  // when present they're shown as fixed, read-only fields instead of pickers.
  const lockedFirmIdEff = lockedFirm?.id ?? lockedFirmId ?? null;
  const branchPinned = Boolean(lockedBranch?.id);
  // When a firm is locked (scope selection, or ROOT managing a specific firm) hide the firm picker.
  const firmPinned = lockedFirmIdEff != null;
  const showFirmPicker = isRoot && !firmPinned;

  const emptyForm = () => ({
    email: '', fullName: '', role: allowedRoles[0] ?? '',
    realEstateFirmId: '', firmBranchId: '',
  });
  const [form, setForm] = useState(emptyForm);
  const [error, setError] = useState(null);
  // Switched-off accounts already on this address (a leaver whose mailbox went to their
  // replacement, or the same person coming back). Non-null puts the form into the "who is this?"
  // step: reactivate one of them, or onboard someone new under their own User ID.
  const [matches, setMatches] = useState(null);
  const [checking, setChecking] = useState(false);

  useEffect(() => {
    if (open) { setForm(emptyForm()); setError(null); setMatches(null); }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);

  const needsFirm = requiresFirm(form.role);
  const needsBranch = requiresBranch(form.role);

  const firmId = firmPinned ? lockedFirmIdEff : (isRoot ? form.realEstateFirmId : currentUser?.realEstateFirmId);

  const firmsQ = useQuery({ queryKey: ['firms'], queryFn: listFirms, enabled: showFirmPicker });
  const activeFirms = (firmsQ.data ?? []).filter((f) => f.active);

  const showBranchPicker = needsBranch && !branchPinned;
  const firmRef = useFirmRef(firmId);
  const branchesQ = useQuery({
    queryKey: ['firms', firmRef, 'branches'],
    queryFn: () => listBranches(firmRef),
    enabled: showBranchPicker && Boolean(firmRef),
  });
  const activeBranches = (branchesQ.data ?? []).filter((b) => b.active);

  useEffect(() => {
    setForm((f) => ({ ...f, firmBranchId: '' }));
  }, [form.realEstateFirmId, form.role]);

  const resolvedBranchId = () => {
    if (!needsBranch) return null;
    if (branchPinned) return lockedBranch.id;
    return form.firmBranchId ? Number(form.firmBranchId) : null;
  };

  // `choice`: {} on a first attempt, { reactivateUserId } or { asNewUser: true } once the creator
  // has said who an address that only switched-off accounts hold belongs to.
  const mut = useMutation({
    mutationFn: (choice = {}) => createUser({
      email: form.email,
      fullName: form.fullName,
      role: form.role,
      realEstateFirmId: needsFirm && firmId ? Number(firmId) : null,
      firmBranchId: resolvedBranchId(),
      ...choice,
    }),
    onSuccess: (created, choice) => {
      qc.invalidateQueries({ queryKey: ['users'] });
      // The address already had an account (an active compliance officer or senior manager
      // elsewhere, or a leaver brought back), so that account joined this entity — say so, since
      // the name on it is theirs and may not be the one just typed.
      if (created?.existingAccount) {
        showToast({
          severity: 'success',
          message: choice?.reactivateUserId
            ? `Reactivated ${created.fullName} (User ID ${created.publicId})`
            : `${created.email} already had an AMLDOCK account (User ID ${created.publicId}) — added to this reporting entity`,
        });
      } else if (created?.publicId) {
        showToast({ severity: 'success', message: `Created ${created.email} — User ID ${created.publicId}` });
      }
      setForm(emptyForm());
      setError(null);
      setMatches(null);
      onClose();
    },
    onError: async (err) => {
      // The server's own backstop: someone it can see had this address, and no choice was made
      // (the address was used between our check and the create). Ask now.
      if (err.response?.status === 409 && err.response?.data?.error === 'INACTIVE_ACCOUNT_EXISTS') {
        try {
          const found = await findEmailMatches(form.email, needsFirm && firmId ? Number(firmId) : null);
          if (found.length > 0) { setError(null); setMatches(found); return; }
        } catch { /* fall through to the server's message */ }
      }
      setError(err.response?.data?.message || 'Failed to create user');
    },
  });

  const submit = async (e) => {
    e.preventDefault();
    setError(null);
    if (!needsFirm || !firmId) { mut.mutate({}); return; }
    setChecking(true);
    try {
      const found = await findEmailMatches(form.email, Number(firmId));
      if (found.length > 0) { setMatches(found); return; }
    } catch (err) {
      setError(err.response?.data?.message || 'Could not check the email address');
      return;
    } finally {
      setChecking(false);
    }
    mut.mutate({});
  };
  const ch = (key) => (e) => setForm((f) => ({ ...f, [key]: e.target.value }));

  const submittable =
    form.email && !isBadEmail(form.email) && form.fullName && form.role &&
    (!needsFirm || firmId) &&
    (!needsBranch || branchPinned || form.firmBranchId);

  if (matches) {
    return (
      <InactiveMatchesStep
        email={form.email}
        matches={matches}
        error={error}
        pending={mut.isPending}
        onReactivate={(id) => mut.mutate({ reactivateUserId: id })}
        onNew={() => mut.mutate({ asNewUser: true })}
        onBack={() => { setMatches(null); setError(null); }}
      />
    );
  }

  return (
    <Box component="form" onSubmit={submit}>
      <DialogContent>
        <Stack spacing={2} sx={{ mt: 1 }}>
          <Typography variant="caption" sx={{ color: tokens.muted }}>
            New users sign in with their email and a one-time code — no password is set.
          </Typography>
          <TextField label="Full name" value={form.fullName} onChange={ch('fullName')} required />
          <TextField label="Email" type="email" value={form.email} onChange={ch('email')} required
                     {...emailFieldProps(form.email)} />
          <FormControl fullWidth required>
            <InputLabel id="role-label">Role</InputLabel>
            <Select labelId="role-label" label="Role" value={form.role} onChange={ch('role')}>
              {allowedRoles.map((r) => <MenuItem key={r} value={r}>{roleLabel(r)}</MenuItem>)}
            </Select>
          </FormControl>

          {/* Fixed firm/branch from the selected scope — read-only, not editable here. */}
          {lockedFirm && needsFirm && (
            <TextField label="Reporting entity" value={lockedFirm.name ?? ''} disabled fullWidth
                       helperText="From the selected scope" />
          )}
          {branchPinned && needsBranch && (
            <TextField label="Branch" value={lockedBranch.name ?? ''} disabled fullWidth
                       helperText="From the selected scope" />
          )}

          {showFirmPicker && needsFirm && (
            <FormControl fullWidth required>
              <InputLabel id="firm-label">Reporting entity</InputLabel>
              <Select labelId="firm-label" label="Reporting entity"
                      value={form.realEstateFirmId}
                      onChange={ch('realEstateFirmId')}
                      disabled={activeFirms.length === 0}>
                {activeFirms.map((f) => (
                  <MenuItem key={f.id} value={f.id}>{f.name}</MenuItem>
                ))}
              </Select>
              {activeFirms.length === 0 && (
                <Typography variant="caption" color="warning.main" sx={{ mt: 0.5 }}>
                  No active reporting entities — create one under <strong>Reporting Entities</strong> first.
                </Typography>
              )}
            </FormControl>
          )}

          {showBranchPicker && (
            <FormControl fullWidth required disabled={!firmId}>
              <InputLabel id="branch-label">Branch</InputLabel>
              <Select labelId="branch-label" label="Branch"
                      value={form.firmBranchId}
                      onChange={ch('firmBranchId')}>
                {activeBranches.map((b) => (
                  <MenuItem key={b.id} value={b.id}>{b.name}</MenuItem>
                ))}
              </Select>
              {firmId && activeBranches.length === 0 && !branchesQ.isLoading && (
                <Typography variant="caption" color="warning.main" sx={{ mt: 0.5 }}>
                  This reporting entity has no active branches — add one under <strong>Reporting Entities</strong> first.
                </Typography>
              )}
            </FormControl>
          )}

          {error && <Alert severity="error">{error}</Alert>}
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose}>Cancel</Button>
        <Button type="submit" variant="contained" disabled={mut.isPending || checking || !submittable}>
          {mut.isPending || checking ? 'Creating…' : 'Create'}
        </Button>
      </DialogActions>
    </Box>
  );
}

/**
 * The address being added belongs only to switched-off accounts. One email can sit on several
 * accounts as long as only one is active, so this is either one of those people coming back
 * (reactivate them, keeping their User ID and history) or someone new who was given the address —
 * typically a replacement inheriting a leaver's company mailbox — who gets an account of their own.
 */
function InactiveMatchesStep({ email, matches, error, pending, onReactivate, onNew, onBack }) {
  const many = matches.length > 1;
  return (
    <>
      <DialogContent>
        <Stack spacing={2} sx={{ mt: 1 }}>
          <Alert severity="info">
            <strong>{email}</strong> was used before by {many ? 'these inactive users' : 'an inactive user'}.
            Is this the same person coming back, or someone new who has been given this address?
          </Alert>
          {matches.map((m) => (
            <Paper key={m.id} variant="outlined" sx={{ p: 2 }}>
              <Stack direction="row" spacing={2} alignItems="center" justifyContent="space-between">
                <Box sx={{ minWidth: 0 }}>
                  <Typography variant="subtitle2">{m.fullName}</Typography>
                  <Typography variant="caption" sx={{ color: tokens.muted, display: 'block' }}>
                    User ID {m.publicId}
                    {m.lastRole ? ` · ${roleLabel(m.lastRole)}` : ''}
                    {m.lastBranchName ? ` · ${m.lastBranchName}` : ''}
                    {m.deactivatedAt ? ` · inactive since ${formatDate(m.deactivatedAt)}` : ''}
                  </Typography>
                </Box>
                <Button variant="outlined" size="small" disabled={pending} onClick={() => onReactivate(m.id)}
                        sx={{ flexShrink: 0 }}>
                  Reactivate
                </Button>
              </Stack>
            </Paper>
          ))}
          <Typography variant="caption" sx={{ color: tokens.muted }}>
            A new user gets their own User ID. {many ? 'The users above stay' : 'The user above stays'} inactive
            with {many ? 'their' : 'its'} history intact, and can&apos;t be reactivated while the new user is active
            on this address.
          </Typography>
          {error && <Alert severity="error">{error}</Alert>}
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button onClick={onBack} disabled={pending}>Back</Button>
        <Button variant="contained" onClick={onNew} disabled={pending}>
          {pending ? 'Creating…' : 'Onboard as new user'}
        </Button>
      </DialogActions>
    </>
  );
}

/**
 * Bulk add from an Excel file: Name, Email, Role (a dropdown in the template).
 *
 * Where each person goes follows from their role. Branch-bound roles (sales manager, branch admin,
 * agent, agent PA, auditor, finance) join one branch — the branch in scope, else one picked here.
 * Firm-wide roles (compliance and support officers, senior managers) join the whole firm.
 *
 * The whole file is checked here before Import is offered, and again on the server, which creates
 * all-or-nothing: if any row fails nothing is created and every reason comes back by row.
 */
function ExcelUserImport({ onClose, currentUser, firmId, lockedBranch }) {
  const qc = useQueryClient();
  const { showToast } = useToast();
  const creatorRole = currentUser?.role;
  const allowedRoles = creatableRoles(creatorRole);
  const allowedSet = new Set(allowedRoles);

  const fileInputRef = useRef(null);
  const [fileName, setFileName] = useState(null);
  const [rows, setRows] = useState([]);
  const [reading, setReading] = useState(false);
  const [parseError, setParseError] = useState(null);
  const [error, setError] = useState(null);
  const [rowErrors, setRowErrors] = useState([]);
  const [pickedBranchId, setPickedBranchId] = useState('');

  // The branch branch-bound rows join. Picked here only when nothing on screen already fixes it.
  const fixedBranch = lockedBranch?.id ? lockedBranch : null;
  const needsPicker = !fixedBranch;
  const firmRef = useFirmRef(firmId);
  const branchesQ = useQuery({
    queryKey: ['firms', firmRef, 'branches'],
    queryFn: () => listBranches(firmRef),
    enabled: needsPicker && Boolean(firmRef),
  });
  const activeBranches = (branchesQ.data ?? []).filter((b) => b.active);
  const targetBranch = fixedBranch
    ?? activeBranches.find((b) => String(b.id) === String(pickedBranchId)) ?? null;

  const anyBranchRow = rows.some((r) => r.role && requiresBranch(r.role));
  const branchMissing = anyBranchRow && !targetBranch?.id;

  const handleFile = async (e) => {
    const file = e.target.files?.[0];
    e.target.value = ''; // allow re-selecting the same file
    if (!file) return;
    setParseError(null); setError(null); setRowErrors([]);
    setReading(true);
    try {
      const parsed = await parseUserWorkbook(file);
      if (parsed.length === 0) throw new Error('No users found in the file — add them under the Name, Email and Role headings.');
      if (parsed.length > MAX_BULK_USERS) {
        throw new Error(`One upload can add at most ${MAX_BULK_USERS} users — this file has ${parsed.length}. Split it into smaller files.`);
      }
      setRows(parsed);
      setFileName(file.name);
    } catch (err) {
      setRows([]); setFileName(null);
      setParseError(err.message || 'Could not read this file.');
    } finally {
      setReading(false);
    }
  };

  const downloadTemplate = async () => {
    try {
      await downloadUserTemplate(allowedRoles);
    } catch {
      showToast({ severity: 'error', message: 'Could not build the template. Try again.' });
    }
  };

  // Every row is checked before Import is offered. The server checks again, and is the authority.
  const emailCounts = rows.reduce((m, r) => {
    const k = r.email.toLowerCase();
    if (k) m.set(k, (m.get(k) ?? 0) + 1);
    return m;
  }, new Map());
  const rowProblem = (r) => {
    if (!r.fullName) return 'Name is missing';
    if (!r.email) return 'Email is missing';
    if (!isValidEmail(r.email)) return 'Email is not valid';
    if (emailCounts.get(r.email.toLowerCase()) > 1) return 'Email appears more than once';
    if (!r.roleText) return 'Role is missing';
    if (!r.role) return `Unknown role “${r.roleText}”`;
    if (!allowedSet.has(r.role)) return `You can’t add ${roleLabel(r.role)} users`;
    return null;
  };
  const problems = rows.map(rowProblem);
  const problemCount = problems.filter(Boolean).length;
  const destinationOf = (r) => {
    if (!r.role) return '—';
    if (!requiresBranch(r.role)) return 'Whole firm';
    return targetBranch?.name ?? 'Pick a branch';
  };

  const mut = useMutation({
    mutationFn: () => bulkCreateUsers({
      realEstateFirmId: firmId != null ? Number(firmId) : null,
      firmBranchId: targetBranch?.id != null ? Number(targetBranch.id) : null,
      rows: rows.map((r) => ({ fullName: r.fullName, email: r.email, role: r.role })),
    }),
    onSuccess: (created) => {
      qc.invalidateQueries({ queryKey: ['users'] });
      showToast({ message: `Added ${created.length} user${created.length === 1 ? '' : 's'}`, severity: 'success' });
      onClose();
    },
    onError: (err) => {
      const data = err.response?.data;
      setRowErrors(data?.fieldErrors ?? []);
      setError(data?.message || 'Import failed — no users were created');
    },
  });

  const canImport = rows.length > 0 && problemCount === 0 && !branchMissing && !mut.isPending;
  const submit = (e) => { e.preventDefault(); if (canImport) mut.mutate(); };

  return (
    <Box component="form" onSubmit={submit}>
      <DialogContent>
        <Stack spacing={2} sx={{ mt: 1 }}>
          <Typography variant="body2" sx={{ color: tokens.muted }}>
            Fill in <strong>Name</strong>, <strong>Email</strong> and <strong>Role</strong> (pick from
            the dropdown) in the template.{' '}
            Branch roles are added to{' '}
            <strong>{targetBranch?.name ?? 'the branch you pick below'}</strong>;
            {' '}AML Compliance Officers, AML Support Officers and Senior Managers are added to the whole firm.
            {` Up to ${MAX_BULK_USERS} users per file. Each person gets a welcome email once the whole list is added.`}
          </Typography>

          <Box>
            <Link component="button" type="button" underline="always" onClick={downloadTemplate}>
              Download Excel template
            </Link>
          </Box>

          <input ref={fileInputRef} type="file" hidden onChange={handleFile}
                 accept=".xlsx,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" />
          <Button variant="outlined" onClick={() => fileInputRef.current?.click()} disabled={reading}>
            {reading ? 'Reading…' : fileName ? `Selected: ${fileName}` : 'Choose Excel file'}
          </Button>

          {parseError && <Alert severity="error">{parseError}</Alert>}

          {needsPicker && (
            <FormControl fullWidth size="small" required={anyBranchRow} error={branchMissing}>
              <InputLabel id="import-branch-label">Branch for branch roles</InputLabel>
              <Select labelId="import-branch-label" label="Branch for branch roles"
                      value={pickedBranchId} onChange={(e) => setPickedBranchId(e.target.value)}>
                {activeBranches.map((b) => <MenuItem key={b.id} value={b.id}>{b.name}</MenuItem>)}
              </Select>
            </FormControl>
          )}

          {rows.length > 0 && (
            <TableContainer component={Paper} variant="outlined" sx={{ maxHeight: 300 }}>
              <Table size="small" stickyHeader sx={{ '& td, & th': { whiteSpace: 'nowrap' } }}>
                <TableHead>
                  <TableRow>
                    <TableCell>#</TableCell>
                    <TableCell>Name</TableCell>
                    <TableCell>Email</TableCell>
                    <TableCell>Role</TableCell>
                    <TableCell>Goes to</TableCell>
                    <TableCell>Status</TableCell>
                  </TableRow>
                </TableHead>
                <TableBody>
                  {rows.map((r, i) => (
                    <TableRow key={i}>
                      <TableCell>{i + 1}</TableCell>
                      <TableCell>{r.fullName || '—'}</TableCell>
                      <TableCell>{r.email || '—'}</TableCell>
                      <TableCell>{r.role ? roleLabel(r.role) : (r.roleText || '—')}</TableCell>
                      <TableCell>{destinationOf(r)}</TableCell>
                      <TableCell>
                        {problems[i]
                          ? <Typography variant="caption" color="error.main">{problems[i]}</Typography>
                          : <Typography variant="caption" color="success.main">Ready</Typography>}
                      </TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            </TableContainer>
          )}

          {problemCount > 0 && (
            <Alert severity="warning">
              {problemCount} row{problemCount === 1 ? ' needs' : 's need'} fixing. Correct the file and choose it again — nothing is added until every row is ready.
            </Alert>
          )}
          {problemCount === 0 && branchMissing && (
            <Alert severity="warning">Pick the branch the branch roles should join.</Alert>
          )}

          {error && (
            <Alert severity="error">
              {error}
              {rowErrors.length > 0 && (
                <Box component="ul" sx={{ m: 0, mt: 1, pl: 2 }}>
                  {rowErrors.map((fe, idx) => (
                    <li key={idx}><strong>{fe.field}</strong> — {fe.message}</li>
                  ))}
                </Box>
              )}
            </Alert>
          )}
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose}>Cancel</Button>
        <Button type="submit" variant="contained" disabled={!canImport}>
          {mut.isPending ? 'Adding…' : rows.length ? `Add ${rows.length} user${rows.length === 1 ? '' : 's'}` : 'Add users'}
        </Button>
      </DialogActions>
    </Box>
  );
}
