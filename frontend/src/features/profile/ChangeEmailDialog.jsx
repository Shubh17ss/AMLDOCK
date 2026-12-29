import { useEffect, useState } from 'react';
import {
  Alert, Box, Button, Dialog, DialogActions, DialogContent, DialogTitle, Stack, TextField, Typography,
} from '@mui/material';
import { requestEmailChange, verifyEmailChange } from '../../api/users.js';
import { OtpCodeField, isCompleteOtp } from '../../components/OtpCodeField.jsx';
import { tokens } from '../../theme/theme.js';

/**
 * Moving your sign-in address, in two steps.
 *
 * <p>The second step is the whole point. Sign-in here is an address plus a one-time code and
 * nothing else, so the address <em>is</em> the credential. Two codes prove the move:
 *
 * <ul>
 *   <li>one sent to the new address, because a typo is unrecoverable by the person who made it: the
 *       code that would fix it goes to a mailbox they cannot open;</li>
 *   <li>one sent to the current address, because otherwise anyone at a signed-in browser could move
 *       the account to a mailbox of their own and keep it.</li>
 * </ul>
 *
 * <p>Nothing changes between the steps. Closing here after sending the codes leaves the account
 * exactly as it was, which is what lets the email say "ignore this and nothing happens". Once it
 * moves, the server signs out every other device.
 */
export function ChangeEmailDialog({ open, currentEmail, onClose, onChanged }) {
  const [step, setStep] = useState('address');   // 'address' | 'code'
  const [newEmail, setNewEmail] = useState('');
  const [currentCode, setCurrentCode] = useState('');
  const [newCode, setNewCode] = useState('');
  const [error, setError] = useState(null);
  const [busy, setBusy] = useState(false);

  // Reset on open, not on close: wiping while the dialog is still fading out shows the form
  // emptying itself on the way past.
  useEffect(() => {
    if (!open) return;
    setStep('address');
    setNewEmail('');
    setCurrentCode('');
    setNewCode('');
    setError(null);
    setBusy(false);
  }, [open]);

  const send = async (e) => {
    e?.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await requestEmailChange(newEmail.trim());
      setStep('code');
    } catch (err) {
      setError(err.response?.data?.message || 'Could not send the codes');
    } finally {
      setBusy(false);
    }
  };

  const confirm = async (e) => {
    e?.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const me = await verifyEmailChange(currentCode, newCode);
      onChanged(me);
    } catch (err) {
      setError(err.response?.data?.message || 'Those codes were not accepted');
    } finally {
      setBusy(false);
    }
  };

  return (
    <Dialog open={open} onClose={busy ? undefined : onClose} maxWidth="xs" fullWidth>
      <DialogTitle>{step === 'address' ? 'Change your email' : 'Confirm the change'}</DialogTitle>

      <DialogContent>
        {step === 'address' ? (
          <Box component="form" onSubmit={send}>
            <Stack spacing={2} sx={{ mt: 0.5 }}>
              <Typography variant="body2" sx={{ color: tokens.muted }}>
                You sign in with this address, so we’ll send one code to the new address and one to{' '}
                <strong>{currentEmail}</strong>. Nothing changes until you enter both. If you can’t
                open your current mailbox, ask your administrator to change it for you.
              </Typography>
              <TextField
                label="New email address"
                type="email"
                value={newEmail}
                onChange={(e) => setNewEmail(e.target.value)}
                required
                autoFocus
                fullWidth
                autoComplete="email"
              />
              {error && <Alert severity="error">{error}</Alert>}
            </Stack>
          </Box>
        ) : (
          <Box component="form" onSubmit={confirm}>
            <Stack spacing={2} sx={{ mt: 0.5 }}>
              <Typography variant="body2" sx={{ color: tokens.muted }}>
                We sent a code to each address. Enter both to finish. You’ll stay signed in here and be
                signed out everywhere else.
              </Typography>
              <OtpCodeField
                label={`Code sent to ${currentEmail}`}
                value={currentCode}
                onChange={setCurrentCode}
                autoFocus
              />
              <OtpCodeField label={`Code sent to ${newEmail.trim()}`} value={newCode} onChange={setNewCode} />
              {error && <Alert severity="error">{error}</Alert>}
            </Stack>
          </Box>
        )}
      </DialogContent>

      <DialogActions sx={{ px: 3, pb: 2 }}>
        {/* Going back re-sends rather than reusing the old codes, which is correct: they are bound
            to the address they were issued for, so a different address needs a different pair. */}
        {step === 'code' && (
          <Button onClick={() => { setStep('address'); setCurrentCode(''); setNewCode(''); setError(null); }} disabled={busy}>
            Use a different address
          </Button>
        )}
        <Box sx={{ flexGrow: 1 }} />
        <Button onClick={onClose} disabled={busy}>Cancel</Button>
        {step === 'address' ? (
          <Button variant="contained" onClick={send} disabled={busy || !newEmail.trim()}>
            {busy ? 'Sending…' : 'Send codes'}
          </Button>
        ) : (
          <Button variant="contained" onClick={confirm} disabled={busy || !isCompleteOtp(currentCode) || !isCompleteOtp(newCode)}>
            {busy ? 'Confirming…' : 'Confirm'}
          </Button>
        )}
      </DialogActions>
    </Dialog>
  );
}
