import { useEffect, useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Alert, Box, Button, Dialog, DialogActions, DialogContent, DialogTitle, Divider, FormControl,
  InputLabel, MenuItem, Select, Stack, TextField, Typography,
} from '@mui/material';
import { updateUser } from '../api/users.js';
import { getUserVetting, saveUserVetting } from '../api/userVetting.js';
import { listBranches } from '../api/firms.js';
import { useFirmRef } from '../hooks/useFirmRef.js';
import {
  assignableRoles, canChangeMemberRole, requiresBranch, roleLabel, roleLevel,
} from '../auth/roles.js';
import { VettingTabs } from '../features/vetting/VettingTabs.jsx';
import { draftChanged, otherUnspecified, toDraft } from '../features/vetting/vettingDraft.js';
import { emailFieldProps, isBadEmail } from '../utils/email.js';
import { tokens } from '../theme/theme.js';

/**
 * Edit one user's seat in a reporting entity: their name and email, and — for whoever may change
 * it (ROOT, and level 1 within its own entity, never on their own row) — their role and branch.
 *
 * <p>A change of role or branch is sent as one request; the server moves the seat
 * (UserService.update → MembershipService.change) and signs the person out, since their session
 * claims the old role. What the move will do is said here first, in the person's terms, so the
 * one who makes it is not surprised by it — see {@link impactOf}.
 *
 * <p>Below that, how the entity vetted them (features/vetting): one record per person per entity,
 * so every branch row of theirs opens the same one. Not for ROOT, who belongs to no entity. Save
 * covers its checklist and note; documents go up as they are picked.
 *
 * Props:
 *   target       the user row being edited (id, fullName, email, role, firmBranchId,
 *                realEstateFirmId, membershipId)
 *   firmId       the reporting entity the row is shown in, when the page fixes one
 *   currentUser  the signed-in user
 *   onClose
 */
export function EditUserDialog({ target, firmId, currentUser, onClose }) {
  const qc = useQueryClient();
  const open = Boolean(target);
  const entityId = target?.realEstateFirmId ?? firmId ?? null;
  const mayChangeRole = Boolean(target) && canChangeMemberRole(currentUser, target);
  // Your own address needs a code from both mailboxes, which only the Profile page asks for.
  const isSelf = Boolean(target) && target.id === currentUser?.userId;
  const roles = useMemo(() => assignableRoles(currentUser?.role), [currentUser?.role]);

  const [form, setForm] = useState({ fullName: '', email: '', role: '', firmBranchId: '' });
  const [error, setError] = useState(null);
  const [vettingTab, setVettingTab] = useState('details');
  // Null until the checklist or note is touched; what was loaded is shown until then.
  const [vettingEdits, setVettingEdits] = useState(null);
  const [vettingErrors, setVettingErrors] = useState(false);

  useEffect(() => {
    if (!target) return;
    setForm({
      fullName: target.fullName ?? '',
      email: target.email ?? '',
      role: target.role ?? '',
      firmBranchId: target.firmBranchId ?? '',
    });
    setError(null);
    setVettingTab('details');
    setVettingEdits(null);
    setVettingErrors(false);
    // The row's identity, not the object: a list refetch hands over a new object for the same seat.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [target?.id, target?.membershipId]);

  const needsBranch = requiresBranch(form.role);
  const firmRef = useFirmRef(entityId);
  const branchesQ = useQuery({
    queryKey: ['firms', firmRef, 'branches'],
    queryFn: () => listBranches(firmRef),
    enabled: open && mayChangeRole && Boolean(firmRef),
  });
  const branches = branchesQ.data ?? [];
  // Active branches to move into, plus the one they are in now even if it has since closed, so the
  // picker never shows a blank for the seat as it stands.
  const branchOptions = branches.filter((b) => b.active || b.id === target?.firmBranchId);
  const branchName = (id) => branches.find((b) => b.id === Number(id))?.name ?? null;

  const roleChanged = mayChangeRole && form.role !== target?.role;
  const branchChanged = mayChangeRole && needsBranch
    && String(form.firmBranchId ?? '') !== String(target?.firmBranchId ?? '');
  const seatChanged = roleChanged || branchChanged;

  const impact = seatChanged
    ? impactOf(target, form.role, needsBranch ? branchName(form.firmBranchId) : null, branchChanged)
    : [];

  const hasVetting = Boolean(target) && target.role !== 'ROOT' && entityId != null;
  const vettingKey = ['userVetting', target?.id ?? null, entityId];
  const vettingSubject = { userId: target?.id, firmId: entityId, membershipId: target?.membershipId };
  const vettingQ = useQuery({
    queryKey: vettingKey,
    queryFn: () => getUserVetting(vettingSubject),
    enabled: hasVetting,
    // Dropped on close: reopening must not start from an old version, which the server would refuse.
    gcTime: 0,
  });
  const vettingDraft = vettingEdits ?? (vettingQ.data ? toDraft(vettingQ.data) : null);
  const vettingChanged = hasVetting && draftChanged(vettingEdits, vettingQ.data);
  const editVetting = (patch) => setVettingEdits((e) => ({ ...(e ?? toDraft(vettingQ.data)), ...patch }));

  const accountChanged = Boolean(target)
    && (form.fullName !== (target.fullName ?? '') || form.email !== (target.email ?? ''));

  const mut = useMutation({
    mutationFn: async () => {
      // Vetting first: a change of role can fold away the seat this row names. Each part is sent
      // only if it changed, so retrying after the second one failed doesn't repeat the first.
      if (vettingChanged) {
        const saved = await saveUserVetting(vettingSubject, vettingEdits);
        qc.setQueryData(vettingKey, saved);
        setVettingEdits(null);
      }
      if (!accountChanged && !seatChanged) return;
      const payload = { fullName: form.fullName, email: form.email };
      if (seatChanged) {
        payload.role = form.role;
        payload.firmBranchId = needsBranch && form.firmBranchId !== '' ? Number(form.firmBranchId) : null;
      }
      await updateUser(target.id, payload, entityId, target.membershipId);
    },
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ['users'] });
      setError(null);
      onClose();
    },
    onError: (err) => setError(err.response?.data?.message || 'Failed to update user'),
  });

  const ch = (k) => (e) => setForm((f) => ({ ...f, [k]: e.target.value }));
  const changeRole = (e) => {
    const role = e.target.value;
    // Moving between branch roles keeps the branch; a firm-wide role has none to keep, and moving
    // down from one has to pick a branch afresh.
    setForm((f) => ({ ...f, role, firmBranchId: requiresBranch(role) ? (f.firmBranchId ?? '') : '' }));
  };
  const submit = (e) => {
    e.preventDefault();
    if (vettingChanged && otherUnspecified(vettingEdits)) {
      // Take them to the field that is stopping the save.
      setVettingErrors(true);
      setVettingTab('details');
      return;
    }
    mut.mutate();
  };

  const branchMissing = mayChangeRole && needsBranch && (form.firmBranchId === '' || form.firmBranchId == null);
  const savable = form.fullName && form.email && !isBadEmail(form.email) && !branchMissing;

  return (
    <Dialog open={open} onClose={onClose} maxWidth="md" fullWidth>
      <Box component="form" onSubmit={submit}>
        <DialogTitle>
          Edit user
          {target?.publicId && (
            <Typography component="span" variant="body2" sx={{ color: tokens.muted, ml: 1 }}>
              User ID {target.publicId}
            </Typography>
          )}
        </DialogTitle>
        <DialogContent>
          <Stack spacing={2} sx={{ mt: 1 }}>
            <TextField label="Full name" value={form.fullName} onChange={ch('fullName')} required />
            <TextField label="Email" type="email" value={form.email} onChange={ch('email')} required
                       disabled={isSelf}
                       {...emailFieldProps(form.email, isSelf
                         ? 'Change your own email from your Profile page.'
                         : 'Applied immediately, without a code sent to the new address — '
                         + 'this is the way to repair a mistyped email, since that person cannot '
                         + 'receive one. Their current address is notified of the change, and they '
                         + 'are signed out everywhere.')} />

            {mayChangeRole ? (
              <>
                <FormControl fullWidth required>
                  <InputLabel id="edit-role-label">Role</InputLabel>
                  <Select labelId="edit-role-label" label="Role" value={form.role} onChange={changeRole}>
                    {roles.map((r) => <MenuItem key={r} value={r}>{roleLabel(r)}</MenuItem>)}
                  </Select>
                </FormControl>

                {needsBranch ? (
                  <FormControl fullWidth required error={branchMissing && roleChanged}>
                    <InputLabel id="edit-branch-label">Branch</InputLabel>
                    <Select labelId="edit-branch-label" label="Branch"
                            value={form.firmBranchId ?? ''} onChange={ch('firmBranchId')}
                            disabled={branchesQ.isLoading}>
                      {branchOptions.map((b) => (
                        <MenuItem key={b.id} value={b.id} disabled={!b.active}>
                          {b.name}{b.active ? '' : ' (deactivated)'}
                        </MenuItem>
                      ))}
                    </Select>
                    {branchMissing && roleChanged && (
                      <Typography variant="caption" color="error" sx={{ mt: 0.5 }}>
                        Pick the branch they will work in.
                      </Typography>
                    )}
                  </FormControl>
                ) : (
                  <Typography variant="body2" sx={{ color: tokens.muted }}>
                    {roleLabel(form.role)} covers every branch of the reporting entity.
                  </Typography>
                )}

                {impact.length > 0 && (
                  <Alert severity="warning" icon={false}>
                    <Typography sx={{ fontWeight: 600, fontSize: '0.9rem', mb: 0.75 }}>
                      What this change does
                    </Typography>
                    <Box component="ul" sx={{ m: 0, pl: 2.25, '& li + li': { mt: 0.5 } }}>
                      {impact.map((line) => (
                        <Typography component="li" key={line} sx={{ fontSize: '0.875rem' }}>{line}</Typography>
                      ))}
                    </Box>
                  </Alert>
                )}
              </>
            ) : target && (
              <Typography variant="body2" sx={{ color: tokens.muted }}>
                Role: <strong>{roleLabel(target.role)}</strong>
                {target.id === currentUser?.userId
                  ? ' — your own role is changed by another compliance officer, support officer or senior manager.'
                  : ''}
              </Typography>
            )}

            {hasVetting && (
              <>
                <Divider />
                <VettingTabs
                  tab={vettingTab}
                  onTabChange={setVettingTab}
                  query={vettingQ}
                  queryKey={vettingKey}
                  subject={vettingSubject}
                  draft={vettingDraft}
                  onDraftChange={editVetting}
                  showErrors={vettingErrors}
                  disabled={mut.isPending}
                />
              </>
            )}

            {error && <Alert severity="error">{error}</Alert>}
          </Stack>
        </DialogContent>
        <DialogActions>
          <Button onClick={onClose}>Cancel</Button>
          <Button type="submit" variant="contained" disabled={mut.isPending || !savable}>
            {mut.isPending ? 'Saving…' : seatChanged ? 'Change role' : 'Save'}
          </Button>
        </DialogActions>
      </Box>
    </Dialog>
  );
}

/**
 * What moving `target` to `role` (at `branch`, for a branch role) will do, in plain words. Mirrors
 * what the server does on the move — MembershipService.change and the access each role carries.
 */
function impactOf(target, role, branch, branchChanged) {
  const from = roleLevel(target.role);
  const to = roleLevel(role);
  const lines = [];
  if (to === 1 && from !== 1) {
    lines.push(`${roleLabel(role)} covers every branch of the reporting entity. Any branch seats they hold here are replaced by this one firm-wide seat.`);
    lines.push('They will be able to manage users, including changing roles.');
  } else if (from === 1 && to !== 1) {
    lines.push(`They will work in ${branch ?? 'the branch you pick'} only, and will no longer manage users.`);
    lines.push('If they also work for another reporting entity, this is refused until they are deactivated there (Auditor is the exception).');
  } else if (branchChanged) {
    lines.push(`They move to ${branch ?? 'the branch you pick'}.`);
  }
  if (role === 'FINANCE') lines.push('Finance has no access to deals or the CDD registers — only the fund transaction register and the management report.');
  if (role === 'AUDIT') lines.push('Auditor can read everything in their branch and change nothing.');
  if ((role === 'FINANCE' || role === 'AUDIT') && from !== 4) {
    lines.push('Finance and Auditor take no training: any open training assignments stay on the register as outstanding.');
  }
  lines.push('Deals they created, their sign-offs and the history stay exactly as they are.');
  lines.push('They are signed out of this reporting entity, and see their new access when they sign back in.');
  return lines;
}
