import { useState } from 'react';
import { Navigate, useLocation, useNavigate } from 'react-router-dom';
import {
  Alert, Box, Button, Link, Stack, TextField, Typography,
} from '@mui/material';
import { OtpCodeField, isCompleteOtp } from '../components/OtpCodeField.jsx';
import { useAuth } from '../auth/AuthContext.jsx';
import { useToast } from '../components/ToastProvider.jsx';
import { AuthShell } from '../site/AuthShell.jsx';

import { tokens, fonts } from '../theme/theme.js';

const NEU_FG     = tokens.ink;
const NEU_MUTED  = tokens.muted;
const NEU_ACCENT = tokens.blue;

export function LoginPage() {
  const { user, status, requestOtp, verifyOtp } = useAuth();
  const location = useLocation();
  const navigate = useNavigate();
  const { showToast } = useToast();
  const [step, setStep] = useState('email'); // 'email' | 'code'
  const [email, setEmail] = useState('');
  const [code, setCode] = useState('');
  // Returned with each code; "Resend code" replaces it, so only the newest email works.
  const [challenge, setChallenge] = useState(null);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState(null);

  if (status === 'authed' && user) {
    const from = location.state?.from?.pathname || '/app';
    return <Navigate to={from} replace />;
  }

  const handleRequest = async (e) => {
    e.preventDefault();
    setSubmitting(true);
    setError(null);
    try {
      setChallenge(await requestOtp(email));
      setStep('code');
      // The server answers the same for every address, so this can't say whether one was sent.
      showToast({ severity: 'success', message: 'If that email has an account, a code is on its way.' });
    } catch (err) {
      setError(err.response?.data?.message || 'Could not request a code — please try again');
    } finally {
      setSubmitting(false);
    }
  };

  const handleVerify = async (e) => {
    e.preventDefault();
    setSubmitting(true);
    setError(null);
    try {
      await verifyOtp(email, code, challenge);
      showToast({ severity: 'success', message: 'Welcome back' });
      const from = location.state?.from?.pathname || '/app';
      navigate(from, { replace: true });
    } catch (err) {
      // 401 is a wrong or expired code; anything else (e.g. 429, too many attempts) keeps its own message.
      setError(err.response?.status === 401 ? 'Invalid OTP' : (err.response?.data?.message || 'Invalid OTP'));
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <AuthShell footer={<>© {new Date().getFullYear()} AMLDOCK</>}>
        <Box sx={{ width: '100%', maxWidth: 400 }}>
          <Stack spacing={0.5} sx={{ mb: 4 }}>
            <Typography variant="h4" sx={{
              fontWeight: 800, color: NEU_FG,
              fontFamily: fonts.display, letterSpacing: '-0.03em',
              fontSize: { xs: '1.7rem', sm: '2.125rem' },
            }}>
              Sign in
            </Typography>
            <Typography variant="body2" sx={{ color: NEU_MUTED }}>
              {step === 'email'
                ? "Enter your email — we'll send you a one-time code."
                : `We sent a 6-digit code to ${email}.`}
            </Typography>
          </Stack>

          {step === 'email' ? (
            <Box component="form" onSubmit={handleRequest}>
              <Stack spacing={2.5}>
                <TextField
                  label="Email"
                  type="email"
                  value={email}
                  onChange={(e) => setEmail(e.target.value)}
                  required autoFocus autoComplete="email" fullWidth
                />
                {error && <Alert severity="error">{error}</Alert>}
                <Button
                  type="submit" variant="contained" size="large"
                  disabled={submitting || !email}
                  sx={{ py: 1.5, mt: 1 }}
                >
                  {submitting ? 'Sending code…' : 'Send code'}
                </Button>
              </Stack>
            </Box>
          ) : (
            <Box component="form" onSubmit={handleVerify}>
              <Stack spacing={2.5}>
                <OtpCodeField value={code} onChange={setCode} autoFocus />
                {error && <Alert severity="error">{error}</Alert>}
                <Button
                  type="submit" variant="contained" size="large"
                  disabled={submitting || !isCompleteOtp(code)}
                  sx={{ py: 1.5, mt: 1 }}
                >
                  {submitting ? 'Verifying…' : 'Verify & sign in'}
                </Button>
                <Box sx={{ display: 'flex', justifyContent: 'space-between' }}>
                  <Link
                    href="#"
                    onClick={(e) => { e.preventDefault(); setStep('email'); setCode(''); setError(null); }}
                    underline="hover"
                    sx={{ fontSize: '0.8rem', color: NEU_MUTED, fontWeight: 500 }}
                  >
                    Use a different email
                  </Link>
                  <Link
                    href="#"
                    onClick={handleRequest}
                    underline="hover"
                    sx={{ fontSize: '0.8rem', color: NEU_ACCENT, fontWeight: 500 }}
                  >
                    Resend code
                  </Link>
                </Box>
              </Stack>
            </Box>
          )}
        </Box>
    </AuthShell>
  );
}
