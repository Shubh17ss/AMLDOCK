import { useState } from 'react';
import { Link as RouterLink } from 'react-router-dom';
import { SiteLayout, PageHead } from '../site/SiteLayout.jsx';
import { Button } from '../site/ui/Button.jsx';
import { Check } from '../site/ui/icons.jsx';
import { CONTACT_EMAIL, LOCATION } from '../site/content/company.js';
import { sendContactMessage } from '../api/contact.js';

// `website` is a honeypot: hidden from people, so only a bot fills it in.
// `agency` carries the entity's legal name — the API's field name for it.
const EMPTY = { name: '', email: '', agency: '', tradingName: '', message: '', website: '' };

/** The required-field marker. Hidden from screen readers: the inputs already say `required`. */
function Req() {
  return <span aria-hidden="true" style={{ color: '#c62828' }}>*</span>;
}

export function ContactPage() {
  const [form, setForm] = useState(EMPTY);
  const [sent, setSent] = useState(false);
  const [sending, setSending] = useState(false);
  const [error, setError] = useState(null);

  const handleChange = (e) => setForm((f) => ({ ...f, [e.target.name]: e.target.value }));

  // Emails the enquiry to the AMLDOCK team. On failure the form keeps what was typed.
  const handleSubmit = async (e) => {
    e.preventDefault();
    if (sending || incomplete) return;
    setSending(true);
    setError(null);
    try {
      await sendContactMessage(form);
      setSent(true);
    } catch (err) {
      const data = err?.response?.data;
      const field = data?.fieldErrors?.[0]?.message;
      setError(field || (err?.response?.status === 400 ? null : data?.message)
        || `We couldn't send your message. Please email ${CONTACT_EMAIL} instead.`);
    } finally {
      setSending(false);
    }
  };

  // Name, work email and message are required; the entity names are optional.
  const incomplete = !form.name.trim() || !form.email.trim() || !form.message.trim();

  return (
    <SiteLayout>
      <PageHead
        title="Book a demo, or ask us anything."
        lead="Tell us a little about your agency. We reply within one business day."
      />

      <section className="site-section site-section--tight" style={{ paddingTop: 0 }}>
        <div className="site-wrap site-contact">
          <dl className="site-dl">
            <div>
              <dt>Email</dt>
              <dd><a href={`mailto:${CONTACT_EMAIL}`}>{CONTACT_EMAIL}</a></dd>
            </div>
            <div>
              <dt>Where we are</dt>
              <dd>{LOCATION}</dd>
            </div>
            <div>
              <dt>Already a customer?</dt>
              <dd><RouterLink className="site-link" to="/login">Sign in</RouterLink></dd>
            </div>
          </dl>

          {sent ? (
            <div className="site-sent" role="status">
              <span className="site-sent__mark"><Check size={20} /></span>
              <h2 className="site-h2">Message sent</h2>
              <p className="site-body">Thanks, {form.name.split(' ')[0]}. We will reply to {form.email} within one business day.</p>
              <Button variant="ghost" onClick={() => { setSent(false); setForm(EMPTY); }}>Send another message</Button>
            </div>
          ) : (
            <form className="site-form" onSubmit={handleSubmit}>
              <div className="site-form__two">
                <div className="site-field">
                  <label htmlFor="c-name">Your name <Req /></label>
                  <input id="c-name" name="name" type="text" autoComplete="name" required value={form.name} onChange={handleChange} />
                </div>
                <div className="site-field">
                  <label htmlFor="c-email">Work email <Req /></label>
                  <input id="c-email" name="email" type="email" autoComplete="email" required value={form.email} onChange={handleChange} />
                </div>
              </div>
              <div className="site-field">
                <label htmlFor="c-agency">Entity Legal Name</label>
                <input id="c-agency" name="agency" type="text" autoComplete="organization" value={form.agency} onChange={handleChange} />
              </div>
              <div className="site-field">
                <label htmlFor="c-trading">Trading Name</label>
                <input id="c-trading" name="tradingName" type="text" value={form.tradingName} onChange={handleChange} />
              </div>
              <div className="site-field">
                <label htmlFor="c-message">How can we help? <Req /></label>
                <textarea
                  id="c-message" name="message" rows={6} required
                  placeholder="For example: how many branches you have and how you keep due diligence files today."
                  value={form.message} onChange={handleChange}
                />
              </div>
              {/* Honeypot: off-screen and out of the tab order, so people never fill it. */}
              <div className="site-hp" aria-hidden="true">
                <label htmlFor="c-website">Website</label>
                <input id="c-website" name="website" type="text" tabIndex={-1} autoComplete="off" value={form.website} onChange={handleChange} />
              </div>
              {error && <p className="site-form__error" role="alert">{error}</p>}
              <div>
                <Button type="submit" disabled={incomplete || sending}>{sending ? 'Sending…' : 'Send message'}</Button>
              </div>
            </form>
          )}
        </div>
      </section>
    </SiteLayout>
  );
}
