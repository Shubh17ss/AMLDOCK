import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Alert, Box, Button, Chip, Dialog, DialogActions, DialogContent, DialogTitle,
  IconButton, Paper, Stack,
  Table, TableBody, TableCell, TableContainer, TableHead, TableRow, TextField,
  Tooltip, Typography,
} from '@mui/material';
import RestartAltIcon from '@mui/icons-material/RestartAlt';
import DeleteOutlineIcon from '@mui/icons-material/DeleteOutline';
import EditIcon from '@mui/icons-material/Edit';
import { deleteUser, listUsers, resetUserPassword, updateUser } from '../../api/users.js';
import { listBranches, listFirms } from '../../api/firms.js';
import { useFirmRef } from '../../hooks/useFirmRef.js';
import { useAuth } from '../../auth/AuthContext.jsx';
import { useDashboardScope } from '../../dashboard/DashboardScope.jsx';
import { canChangeMemberStatus, canManageMember, creatableRoles, roleLabel } from '../../auth/roles.js';
import { CreateUserDialog } from '../../components/CreateUserDialog.jsx';
import { EditUserDialog } from '../../components/EditUserDialog.jsx';
import { SearchField, matchesSearch } from '../../components/SearchField.jsx';
import { InstantSwitch } from '../../components/InstantSwitch.jsx';
import { PageHeader } from '../../components/PageHeader.jsx';
import { SkeletonTable } from '../../components/SkeletonTable.jsx';
import AddIcon from '@mui/icons-material/PersonAddAlt1';
import { tokens } from '../../theme/theme.js';

export function UsersAdminPage() {
  const qc = useQueryClient();
  const { user: currentUser } = useAuth();
  // The Users list follows the firm/branch selected in the sidebar scope selector.
  const { firm, branch } = useDashboardScope();
  const usersQ = useQuery({
    queryKey: ['users', firm?.id ?? null, branch?.id ?? null],
    queryFn: () => listUsers({ firmId: firm?.id, branchId: branch?.id }),
  });
  const firmsQ = useQuery({ queryKey: ['firms'], queryFn: listFirms });
  const firmsById = useMemo(() => {
    const map = new Map();
    (firmsQ.data ?? []).forEach((f) => map.set(f.id, f));
    return map;
  }, [firmsQ.data]);
  const [createOpen, setCreateOpen] = useState(false);
  const [resetTarget, setResetTarget] = useState(null);
  const [editTarget, setEditTarget] = useState(null);
  const [search, setSearch] = useState('');

  // Filtered client-side: the list is already narrowed to the actor's tier and the selected
  // scope, so it's small enough that a round trip per keystroke would buy nothing. Searching
  // the role label as well as the raw value means "auditor" finds an AUDIT user. The User ID too,
  // since one email can belong to several accounts (only one of them active).
  const rows = useMemo(
    () => (usersQ.data ?? []).filter(
      (u) => matchesSearch(search, u.publicId, u.fullName, u.email, u.role, roleLabel(u.role)),
    ),
    [usersQ.data, search],
  );

  // The API already scopes the list (ROOT: everyone, level 1: their own entity). This mirrors
  // UserService.assertCanManage so we don't offer controls the API will reject: level 1 manages
  // everyone in its entity, compliance officers, support officers and senior managers alike.
  // Nobody removes or suspends themselves; editing your own name is fine, your own role is not
  // (EditUserDialog hides it).
  const isRoot = currentUser?.role === 'ROOT';
  const canEdit = (u) => canManageMember(currentUser, u);
  const canManage = (u) => canManageMember(currentUser, u) && u.id !== currentUser?.userId;
  const canSetStatus = (u) => canChangeMemberStatus(currentUser, u) && u.id !== currentUser?.userId;

  const updateMut = useMutation({
    mutationFn: ({ id, payload, firmId, membershipId }) => updateUser(id, payload, firmId, membershipId),
  });

  /**
   * Suspend or restore an account.
   *
   * Awaits the invalidation as well as the PATCH, because InstantSwitch drops its optimistic
   * position the moment this settles — returning before the list has refetched would hand the
   * switch back a value it is about to replace, and the thumb would flick twice.
   */
  const toggleActive = async (u, active) => {
    try {
      await updateMut.mutateAsync({
        id: u.id, payload: { active }, firmId: u.realEstateFirmId, membershipId: u.membershipId,
      });
      await qc.invalidateQueries({ queryKey: ['users'] });
    } catch (err) {
      // Matching the delete handler on this page. The switch returns to the server's value on its
      // own; this says why, which "it sprang back" alone does not.
      window.alert(err.response?.data?.message || 'Could not change this account’s status');
      throw err;
    }
  };
  const deleteMut = useMutation({
    mutationFn: (u) => deleteUser(u.id, u.realEstateFirmId, u.membershipId),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['users'] }),
    onError: (err) => window.alert(err.response?.data?.message || 'Failed to delete user'),
  });

  return (
    <Stack spacing={3}>
      <PageHeader
        eyebrow={[
          // No count until the list arrives: "0 users" while loading reads as an empty entity.
          usersQ.isLoading ? null
            : search
              ? `${rows.length} of ${usersQ.data?.length ?? 0} users`
              : `${usersQ.data?.length ?? 0} users`,
          firm?.name ?? (isRoot ? 'all reporting entities' : 'your reporting entity'),
          branch?.name,
        ].filter(Boolean).join(' · ')}
        title="Users"
        actions={creatableRoles(currentUser?.role).length > 0 && (
          <Button variant="contained" startIcon={<AddIcon />} onClick={() => setCreateOpen(true)}>
            Add user
          </Button>
        )}
      />

      {usersQ.isError && <Alert severity="error">Failed to load users.</Alert>}

      <SearchField value={search} onChange={setSearch} placeholder="Search User ID, name, email or role…" />

      {/* The same placeholder the CDD registers show while their first page loads, rather than an
          empty table saying "No users yet" before the server has answered. */}
      {usersQ.isLoading ? <SkeletonTable rows={6} columns={8} /> : (
        <TableContainer component={Paper}>
          <Table size="small">
            <TableHead>
              <TableRow>
                <TableCell>User ID</TableCell>
                <TableCell>Name</TableCell>
                <TableCell>Email</TableCell>
                <TableCell>Role</TableCell>
                <TableCell>Reporting entity</TableCell>
                <TableCell>Branch</TableCell>
                <TableCell>Active</TableCell>
                <TableCell align="right">Actions</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {rows.map((u) => (
                <UserRow
                  // One row per seat: someone in several branches is listed once in each.
                  key={u.membershipId ?? `user-${u.id}`}
                  user={u}
                  // For another administrator who lost theirs. Your own is changed on your Profile
                  // page, with the current one; the server refuses it here.
                  canResetPassword={isRoot && u.role === 'ROOT' && u.id !== currentUser?.userId}
                  canEdit={canEdit(u)}
                  canDelete={canManage(u)}
                  // Mirrors the server: whoever may manage a user may suspend them, and so may their
                  // firm-level peers (UserService.assertCanChangeStatus). Nobody may suspend themselves:
                  // UserService.update refuses it, because a firm whose only compliance officer switched
                  // their own account off would have nobody left to switch it on.
                  canToggleActive={canSetStatus(u)}
                  firmName={u.realEstateFirmId
                    ? (firmsById.get(u.realEstateFirmId)?.name ?? `#${u.realEstateFirmId}`)
                    : null}
                  firmActive={firmsById.get(u.realEstateFirmId)?.active !== false}
                  onToggleActive={(v) => toggleActive(u, v)}
                  onResetPassword={() => setResetTarget(u)}
                  onEdit={() => setEditTarget(u)}
                  onDelete={() => {
                    if (window.confirm(`Delete ${u.email} (User ID ${u.publicId})? This cannot be undone.`)) deleteMut.mutate(u);
                  }}
                />
              ))}
              {rows.length === 0 && (
                <TableRow>
                  <TableCell colSpan={8} align="center" sx={{ py: 4, color: tokens.muted }}>
                    {search ? `No users match “${search}”.` : 'No users yet.'}
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
        </TableContainer>
      )}

      <CreateUserDialog open={createOpen} onClose={() => setCreateOpen(false)} currentUser={currentUser}
                        lockedFirm={firm} lockedBranch={branch} />
      <ResetPasswordDialog target={resetTarget} onClose={() => setResetTarget(null)} />
      <EditUserDialog target={editTarget} currentUser={currentUser} onClose={() => setEditTarget(null)} />
    </Stack>
  );
}

/** Single row, lazily fetches the user's branch name when they have one. */
function UserRow({ user, firmName, firmActive, canResetPassword, canEdit, canDelete, canToggleActive,
                   onToggleActive, onResetPassword, onEdit, onDelete }) {
  // Only brokers carry a branch; lazy-load just for those rows.
  const firmRef = useFirmRef(user.firmBranchId ? user.realEstateFirmId : null);
  const branchesQ = useQuery({
    queryKey: ['firms', firmRef, 'branches'],
    queryFn: () => listBranches(firmRef),
    enabled: Boolean(user.firmBranchId && firmRef),
  });
  const branch = user.firmBranchId ? branchesQ.data?.find((b) => b.id === user.firmBranchId) : null;
  const branchName = user.firmBranchId ? (branch?.name ?? `#${user.firmBranchId}`) : null;
  // Mirrors UserService.assertScopeActive: nobody is switched back on inside a deactivated entity
  // or branch. Switching off is still offered, since the cascade normally does it already.
  const scopeClosed = !user.active && (!firmActive || branch?.active === false)
    ? (firmActive ? 'Branch is deactivated — reactivate the branch first'
      : 'Reporting entity is deactivated — reactivate it first')
    : null;

  return (
    <TableRow>
      <TableCell sx={{ fontVariantNumeric: 'tabular-nums' }}>{user.publicId}</TableCell>
      <TableCell>{user.fullName}</TableCell>
      <TableCell>{user.email}</TableCell>
      <TableCell><Chip size="small" label={roleLabel(user.role)} /></TableCell>
      <TableCell>{firmName ?? '—'}</TableCell>
      <TableCell>{branchName ?? '—'}</TableCell>
      <TableCell>
        {/* Read-only rather than silently inert for anyone the API would refuse — and it does
            still refuse: this only decides whether to offer the control. */}
        {scopeClosed && canToggleActive ? (
          <Tooltip title={scopeClosed}>
            <span><InstantSwitch checked={user.active} disabled onToggle={onToggleActive} /></span>
          </Tooltip>
        ) : (
          <InstantSwitch checked={user.active} disabled={!canToggleActive} onToggle={onToggleActive} />
        )}
      </TableCell>
      <TableCell align="right">
        {canEdit && (
          <Tooltip title="Edit user, role or branch">
            <IconButton size="small" onClick={onEdit}>
              <EditIcon fontSize="small" />
            </IconButton>
          </Tooltip>
        )}
        {canResetPassword && (
          <Tooltip title="Reset password">
            <IconButton size="small" onClick={onResetPassword}>
              <RestartAltIcon fontSize="small" />
            </IconButton>
          </Tooltip>
        )}
        {canDelete && (
          <Tooltip title="Delete user">
            <IconButton size="small" color="error" onClick={onDelete}>
              <DeleteOutlineIcon fontSize="small" />
            </IconButton>
          </Tooltip>
        )}
      </TableCell>
    </TableRow>
  );
}

function ResetPasswordDialog({ target, onClose }) {
  const [newPassword, setNewPassword] = useState('');
  const [error, setError] = useState(null);
  const open = Boolean(target);

  const mut = useMutation({
    mutationFn: () => resetUserPassword(target.id, newPassword),
    onSuccess: () => { setNewPassword(''); setError(null); onClose(); },
    onError: (err) => setError(err.response?.data?.message || 'Failed to reset password'),
  });

  const submit = (e) => { e.preventDefault(); mut.mutate(); };

  return (
    <Dialog open={open} onClose={onClose} maxWidth="xs" fullWidth>
      <Box component="form" onSubmit={submit}>
        <DialogTitle>Reset password</DialogTitle>
        <DialogContent>
          <Stack spacing={2} sx={{ mt: 1 }}>
            <Typography>For <strong>{target?.email}</strong> (User ID {target?.publicId})</Typography>
            <TextField label="New password" type="password" value={newPassword}
                       onChange={(e) => setNewPassword(e.target.value)} required helperText="At least 8 characters" />
            {error && <Alert severity="error">{error}</Alert>}
          </Stack>
        </DialogContent>
        <DialogActions>
          <Button onClick={onClose}>Cancel</Button>
          <Button type="submit" variant="contained" disabled={mut.isPending}>
            {mut.isPending ? 'Saving…' : 'Reset'}
          </Button>
        </DialogActions>
      </Box>
    </Dialog>
  );
}
