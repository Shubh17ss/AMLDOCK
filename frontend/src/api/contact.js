import { apiClient } from './client';

/** The public website's contact form: emails the enquiry to the AMLDOCK team. */
export async function sendContactMessage({ name, email, agency, tradingName, message, website }) {
  await apiClient.post('/contact', { name, email, agency, tradingName, message, website });
}
