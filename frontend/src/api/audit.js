import { apiClient } from './client.js';
import { path } from './path.js';

export const AUDIT_ACTIONS = [
  'USER_LOGIN', 'USER_LOGIN_FAILED', 'USER_LOGOUT',
  'USER_CREATED', 'USER_UPDATED', 'USER_PASSWORD_RESET', 'USER_PASSWORD_CHANGED',
  'USER_WELCOME_EMAIL_SENT', 'USER_WELCOME_EMAIL_FAILED', 'ROLE_CHANGED', 'USER_VETTING_UPDATED',
  'DEAL_CREATED', 'DEAL_SUBMITTED_FOR_REVIEW', 'DEAL_PUT_ON_HOLD', 'DEAL_RESUMED',
  'DEAL_VERIFIED', 'DEAL_CLOSED', 'DEAL_REVERTED', 'DEAL_DELETED', 'DEAL_NOTE_ADDED', 'DEAL_OVERRIDDEN',
  'NODE_CREATED', 'NODE_UPDATED', 'NODE_DELETED', 'NODE_VERIFICATION_CLEARED',
  'EDGE_CREATED', 'EDGE_UPDATED', 'EDGE_DELETED', 'STRUCTURE_REORDERED', 'STRUCTURE_ROOT_CHANGED',
  'DOCUMENT_UPLOADED', 'DOCUMENT_DOWNLOADED', 'DOCUMENT_DELETED', 'DOCUMENT_MOVED',
  'DOCUMENT_REVIEW_SET', 'DOCUMENT_REVIEW_COMPLETED',
  'OCR_COMPLETED', 'OCR_FAILED', 'VERIFICATION_TRIGGERED',
  'PEP_CHECK_REQUESTED', 'PEP_CHECK_COMPLETED', 'PEP_CHECK_FAILED', 'PEP_CHECK_OVERRIDDEN',
  'EIV_LINK_CREATED', 'EIV_CHECK_COMPLETED', 'EIV_CHECK_EXPIRED', 'EIV_CHECK_CANCELLED',
  'FIRM_CREATED', 'FIRM_UPDATED', 'FIRM_DEACTIVATED', 'FIRM_ACTIVATED', 'FIRM_DELETED',
  'BRANCH_CREATED', 'BRANCH_UPDATED', 'BRANCH_DELETED', 'BRANCH_DEACTIVATED', 'BRANCH_ACTIVATED',
  'ENTITY_QUERY_RAISED', 'ENTITY_QUERY_RESOLVED', 'ENTITY_QUERY_DELETED',
  'PLATFORM_ISSUE_RAISED', 'PLATFORM_ISSUE_RESOLVED',
  'ANNOUNCEMENT_SENT', 'ANNOUNCEMENT_BANNER_ENDED',
];

export const AUDIT_ENTITY_TYPES = [
  'User', 'Deal', 'Document', 'ComplianceDocument', 'DocumentReview',
  'OwnershipNode', 'OwnershipEdge', 'RealEstateFirm', 'FirmBranch', 'EntityQuery', 'PlatformIssue', 'Announcement',
];

export async function searchAudit(params = {}) {
  const cleaned = Object.fromEntries(
    Object.entries(params).filter(([, v]) => v !== '' && v !== null && v !== undefined),
  );
  const { data } = await apiClient.get('/audit', { params: cleaned });
  return data;
}

export async function listAuditForDeal(dealId) {
  const { data } = await apiClient.get(path`/audit/deal/${dealId}`);
  return data;
}
