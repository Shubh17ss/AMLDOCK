import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Alert, Button, Card, CardContent, Chip, Divider, IconButton, Paper, Stack, Table, TableBody,
  TableCell, TableContainer, TableHead, TableRow, Tooltip, Typography,
} from '@mui/material';
import EditIcon from '@mui/icons-material/Edit';
import DeleteOutlineIcon from '@mui/icons-material/DeleteOutline';
import { deleteUser, listUsers } from '../../api/users.js';
import { canManageMember, roleLabel } from '../../auth/roles.js';
import { CreateUserDialog } from '../../components/CreateUserDialog.jsx';
import { EditUserDialog } from '../../components/EditUserDialog.jsx';
import { tokens } from '../../theme/theme.js';


/**
 * Users belonging to a single firm, with add / edit (name, email, role, branch) / delete.
 * Scoped by `firmId`; ROOT may manage any firm, level 1 is pinned to its own server-side.
 */
export function FirmUsersCard({ firmId, currentUser, title = 'Firm users' }) {
  const qc = useQueryClient();
  const usersQ = useQuery({ queryKey: ['users'], queryFn: listUsers });
  const [createOpen, setCreateOpen] = useState(false);
  const [editTarget, setEditTarget] = useState(null);

  const rows = (usersQ.data ?? []).filter((u) => u.realEstateFirmId === firmId);

  // Mirrors UserService.assertCanManage (see canManageMember): ROOT manages anyone in a firm, and
  // level 1 everyone in its own. Nobody manages their own row from here.
  const isProtected = (u) => {
    if (currentUser?.role === 'ROOT') return false;
    if (u.id === currentUser?.userId) return true;
    return !canManageMember(currentUser, u);
  };

  const deleteMut = useMutation({
    mutationFn: (u) => deleteUser(u.id, firmId, u.membershipId),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['users'] }),
    onError: (err) => window.alert(err.response?.data?.message || 'Failed to delete user'),
  });

  return (
    <Card>
      <CardContent>
        <Stack direction="row" justifyContent="space-between" alignItems="center" sx={{ mb: 1 }}>
          <Typography variant="h6">{title}</Typography>
          <Button variant="contained" onClick={() => setCreateOpen(true)}>+ Add user</Button>
        </Stack>
        <Divider sx={{ mb: 2 }} />

        {usersQ.isError && <Alert severity="error">Failed to load users.</Alert>}

        <TableContainer component={Paper} variant="outlined">
          <Table size="small">
            <TableHead>
              <TableRow>
                <TableCell>User ID</TableCell>
                <TableCell>Name</TableCell>
                <TableCell>Email</TableCell>
                <TableCell>Role</TableCell>
                <TableCell align="right">Actions</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {rows.map((u) => {
                const protectedRow = isProtected(u);
                return (
                  <TableRow key={u.membershipId ?? `user-${u.id}`}>
                    <TableCell sx={{ fontVariantNumeric: 'tabular-nums' }}>{u.publicId}</TableCell>
                    <TableCell>{u.fullName}</TableCell>
                    <TableCell>{u.email}</TableCell>
                    <TableCell><Chip size="small" label={roleLabel(u.role)} /></TableCell>
                    <TableCell align="right">
                      {protectedRow ? (
                        <Typography variant="caption" sx={{ color: tokens.muted }}>—</Typography>
                      ) : (
                        <>
                          <Tooltip title="Edit user, role or branch">
                            <IconButton size="small" onClick={() => setEditTarget(u)}>
                              <EditIcon fontSize="small" />
                            </IconButton>
                          </Tooltip>
                          <Tooltip title="Delete user">
                            <IconButton size="small" color="error"
                              onClick={() => {
                                if (window.confirm(`Delete ${u.email} (User ID ${u.publicId})? This cannot be undone.`)) deleteMut.mutate(u);
                              }}>
                              <DeleteOutlineIcon fontSize="small" />
                            </IconButton>
                          </Tooltip>
                        </>
                      )}
                    </TableCell>
                  </TableRow>
                );
              })}
              {rows.length === 0 && (
                <TableRow>
                  <TableCell colSpan={5} align="center" sx={{ py: 3, color: tokens.muted }}>
                    No users yet.
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
        </TableContainer>
      </CardContent>

      <CreateUserDialog
        open={createOpen}
        onClose={() => setCreateOpen(false)}
        currentUser={currentUser}
        lockedFirmId={firmId}
      />
      <EditUserDialog target={editTarget} firmId={firmId} currentUser={currentUser}
                      onClose={() => setEditTarget(null)} />
    </Card>
  );
}
