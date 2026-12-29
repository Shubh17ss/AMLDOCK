import { apiClient } from './client.js';
import { path } from './path.js';
import { PICKABLE_ID_DOCUMENT_TYPES as CATALOGUE_ID_TYPES } from './documents.js';

/**
 * The kinds of owner a structure is built from. Any may sit above or below any other, except
 * INDIVIDUAL, which is always a leaf — see `isLeafOnly` on the server's NodeType.
 *
 * Keep in sync with `nz.amldock.ownership.NodeType` and `chk_ownership_node_type` (V34).
 */
export const NODE_TYPES = [
  { value: 'INDIVIDUAL', label: 'Individual' },
  { value: 'PRIVATE_COMPANY', label: 'Private company' },
  { value: 'LISTED_COMPANY', label: 'Listed company' },
  { value: 'TRUSTEE_COMPANY', label: 'Trustee company' },
  { value: 'TRUST', label: 'Trust' },
  { value: 'PARTNERSHIP', label: 'Partnership' },
  { value: 'LIMITED_PARTNERSHIP', label: 'Limited partnership' },
  { value: 'INCORPORATED_SOCIETY', label: 'Incorporated society' },
  { value: 'CHARITY', label: 'Charity' },
  { value: 'GOVERNMENT_AGENCY', label: 'Government agency' },
  { value: 'DECEASED_ESTATE', label: 'Deceased estate' },
  { value: 'OTHER', label: 'Other entity' },
];

/** Superseded by PRIVATE_COMPANY in V34, kept so any stored value still renders a name. */
const LEGACY_NODE_LABELS = { NZ_COMPANY: 'Private company' };

export const nodeTypeLabel = (value) =>
  NODE_TYPES.find((t) => t.value === value)?.label
  ?? LEGACY_NODE_LABELS[value]
  ?? value
  ?? '—';

/**
 * What a node's display name is called, per type. It is the same column either way — only the
 * question changes, and asking a trust for a "display name" is asking nobody's question.
 */
const NAME_LABEL = {
  INDIVIDUAL: 'Name',
  PRIVATE_COMPANY: 'Company name',
  LISTED_COMPANY: 'Company name',
  TRUSTEE_COMPANY: 'Company name',
  TRUST: 'Trust name',
  PARTNERSHIP: 'Partnership name',
  LIMITED_PARTNERSHIP: 'Partnership name',
  INCORPORATED_SOCIETY: 'Society name',
  CHARITY: 'Charity name',
  GOVERNMENT_AGENCY: 'Agency name',
  DECEASED_ESTATE: 'Estate name',
};

export const nameLabelFor = (nodeType) => NAME_LABEL[nodeType] ?? 'Display name';

/** An individual never owns anything, so the tree offers no way to give one children. */
export const isLeafOnlyType = (value) => value === 'INDIVIDUAL';

/**
 * The capacities an individual appears in on one deal. An edge between two nodes carries the
 * ownership percentage; this is the answer to what the person is, and the only role the UI sets.
 *
 * A node holds a set of these, not one — the same human is routinely settlor, trustee and
 * appointer of the same family trust, and until V43 only the first of those could be recorded.
 *
 * Keep in sync with `nz.amldock.ownership.PersonRole`. There is no longer a CHECK constraint to
 * match: the column is a delimited list, and PersonRoleSetConverter enforces the vocabulary.
 */
export const PERSON_ROLES = [
  { value: 'OWNER_25_PLUS', label: '25%+ ownership' },
  { value: 'TRUSTEE', label: 'Trustee' },
  { value: 'SETTLOR', label: 'Settlor' },
  { value: 'EFFECTIVE_CONTROLLER', label: 'Effective controller (director)' },
  { value: 'ACTING_ON_BEHALF_OF_CLIENT', label: 'Acting on behalf of client' },
  { value: 'APPOINTER', label: 'Appointer' },
  { value: 'EXECUTOR', label: 'Executor' },
  { value: 'PARTNER', label: 'Partner' },
  { value: 'PROTECTOR', label: 'Protector' },
  { value: 'GUARANTOR', label: 'Guarantor' },
  { value: 'BENEFICIARY', label: 'Beneficiary' },
];

export const personRoleLabel = (value) =>
  PERSON_ROLES.find((r) => r.value === value)?.label ?? value ?? '—';

/**
 * A node's whole set of capacities, in one line. Empty is null rather than a dash, so callers can
 * leave the row out entirely instead of printing a placeholder nobody asked for.
 */
export const personRolesLabel = (roles) =>
  (roles?.length ? roles.map(personRoleLabel).join(', ') : null);

/**
 * What a node of each type will accept on its Documents tab.
 *
 * A type absent from this map has no restriction, which since the individual list was added
 * means OTHER alone. Mirrors `NodeType.acceptedDocumentTypes()`, which is where it is enforced —
 * this only narrows the picker.
 */
export const ACCEPTED_DOCUMENT_TYPES = {
  // A person carries identity documents, the evidence behind an address or a source of funds,
  // and the results of the checks run against them. Everything else on the catalogue belongs to
  // an entity. Mirrors NodeType.INDIVIDUAL_DOCUMENTS, which is where it is enforced.
  INDIVIDUAL: [
    'NZ_PASSPORT', 'AU_PASSPORT', 'OVERSEAS_PASSPORT', 'NZ_DRIVER_LICENCE', 'AU_DRIVER_LICENCE',
    'PROOF_OF_ADDRESS', 'BANK_CARD', 'BANK_STATEMENT', 'CERTIFICATE_OF_CITIZENSHIP',
    'FOREIGN_CITIZENSHIP_CERTIFICATE', 'BIRTH_CERTIFICATE', 'MARRIAGE_CERTIFICATE',
    'DEATH_CERTIFICATE', 'INTERNATIONAL_DRIVING_PERMIT', 'NATIONAL_IDENTITY_CARD',
    'FOREIGN_IDENTITY_CARD', 'KIWI_ACCESS_CARD', 'GOVERNMENT_CARD', 'GOVERNMENT_STATEMENT',
    'SOURCE_OF_FUNDS_WEALTH', 'TAX_RETURN', 'WAGE_SLIP', 'ELECTRONIC_ID_VERIFICATION_RESULT',
    'BIOMETRIC_VERIFICATION_RESULT', 'ENDURING_POWER_OF_ATTORNEY', 'CERTIFICATE_OF_NON_REVOCATION',
    'WEB_SEARCH_RESULT', 'LETTER_FROM_TRUSTED_REFEREE', 'REFUGEE_TRAVEL_DOCUMENT', 'OTHER',
  ],
  TRUSTEE_COMPANY: ['COMPANY_CERT', 'COMPANY_EXTRACT', 'OTHER'],
  LIMITED_PARTNERSHIP: [
    'COMPANY_CERT', 'LIMITED_PARTNERSHIP_EXTRACT', 'PARTNERSHIP_STRUCTURE',
    'PARTNERSHIP_AGREEMENT', 'BANK_STATEMENT', 'SOURCE_OF_FUNDS_WEALTH',
    'FINANCIAL_STATEMENTS', 'REGISTRY_SEARCH_RESULT', 'WEB_SEARCH_RESULT', 'TAX_RETURN',
    'PROOF_OF_ADDRESS', 'OTHER',
  ],
  PARTNERSHIP: [
    'COMPANY_CERT', 'PARTNERSHIP_STRUCTURE', 'PARTNERSHIP_AGREEMENT', 'BANK_STATEMENT',
    'SOURCE_OF_FUNDS_WEALTH', 'FINANCIAL_STATEMENTS', 'REGISTRY_SEARCH_RESULT',
    'WEB_SEARCH_RESULT', 'TAX_RETURN', 'PROOF_OF_ADDRESS', 'OTHER',
  ],
  LISTED_COMPANY: [
    'COMPANY_CERT', 'EXCHANGE_REGISTRATION_SEARCH_RESULT', 'GOVERNMENT_STATEMENT', 'OTHER',
  ],
  INCORPORATED_SOCIETY: [
    'SOCIETY_RULES', 'BANK_STATEMENT', 'SOURCE_OF_FUNDS_WEALTH', 'FINANCIAL_STATEMENTS',
    'REGISTRY_SEARCH_RESULT', 'OTHER',
  ],
  CHARITY: [
    'CHARITIES_REGISTER_INFORMATION', 'BANK_STATEMENT', 'SOURCE_OF_FUNDS_WEALTH',
    'FINANCIAL_STATEMENTS', 'OTHER',
  ],
  GOVERNMENT_AGENCY: ['REGISTRY_SEARCH_RESULT', 'OTHER'],
  DECEASED_ESTATE: ['PROBATE_OR_WILL', 'OTHER'],
  TRUST: [
    'TRUST_DEED', 'AMENDMENTS_OR_VARIATIONS', 'TRUSTEES_RESOLUTION', 'BANK_STATEMENT',
    'SOURCE_OF_FUNDS_WEALTH', 'FINANCIAL_STATEMENTS', 'REGISTRY_SEARCH_RESULT',
    'WEB_SEARCH_RESULT', 'OTHER',
  ],
  PRIVATE_COMPANY: [
    'COMPANY_CERT', 'COMPANY_EXTRACT', 'OWNERSHIP_STRUCTURE', 'COMPANY_CONSTITUTION',
    'BANK_STATEMENT', 'SOURCE_OF_FUNDS_WEALTH', 'FINANCIAL_STATEMENTS', 'REGISTRY_SEARCH_RESULT',
    'WEB_SEARCH_RESULT', 'TAX_RETURN', 'PROOF_OF_ADDRESS', 'OTHER',
  ],
};

/**
 * What a trust was set up to do. Risk-relevant in its own right, but nothing here changes
 * the deal's rating — only TRUST_HOLDING_COMPLEXITY does that.
 */
export const TRUST_TYPES = [
  { value: 'FAMILY', label: 'Family trust' },
  { value: 'CHARITABLE', label: 'Charitable trust' },
  { value: 'INVESTMENT', label: 'Investment trust' },
  { value: 'TESTAMENTARY', label: 'Testamentary trust' },
  { value: 'ASSET_PROTECTION', label: 'Asset protection trust' },
  { value: 'SUPERANNUATION', label: 'Superannuation trust' },
  { value: 'INHERITANCE_DEFINED_INTEREST', label: 'Inheritance / defined interest trust' },
];

export const trustTypeLabel = (value) =>
  TRUST_TYPES.find((t) => t.value === value)?.label ?? value ?? '';

/**
 * How much the trust holds, in ascending order of what it costs the deal: nothing, +2, +4, +6.
 *
 * Unascertainable scores highest, above an extensive portfolio, because not knowing what a trust
 * holds is worse than knowing it holds a great deal. The points themselves live on the server
 * (DealRiskService) and are deliberately not mirrored here - the Risk tab reads the workings
 * back off the API rather than recomputing them.
 */
export const TRUST_HOLDING_COMPLEXITY = [
  { value: 'SINGLE_PROPERTY_ASSET', label: 'Single property asset' },
  { value: 'MORE_THAN_ONE_PROPERTY_ASSET', label: 'More than one property asset' },
  { value: 'EXTENSIVE_DIVERSE_PORTFOLIO', label: 'Extensive / diverse asset portfolio' },
  { value: 'UNASCERTAINABLE', label: 'Unascertainable' },
];

/** The nominee question's three states — the only tri-state answer on the company form. */
export const NOMINEE_OPTIONS = [
  { value: 'NOT_ASKED', label: 'Not asked' },
  { value: 'YES', label: 'Yes' },
  { value: 'NO', label: 'No' },
];

// The same catalogue the deal form scans from — a node's ID type and a scanned document's type
// name the same thing, so they must not drift into two lists. "Unidentified ID" is left out:
// it is what a scan starts as, never something to choose.
export const ID_DOCUMENT_TYPES = CATALOGUE_ID_TYPES;

/**
 * Which party a structure describes. The client's is the deal's compliance subject — the vendor's
 * on a sale, the purchaser's on a purchase. The other party's is recorded once the deal has closed
 * as completed, and feeds none of risk, readiness or versions.
 *
 * Keep in sync with `nz.amldock.ownership.StructureSide`.
 */
export const STRUCTURE_SIDES = { VENDOR: 'VENDOR', PURCHASER: 'PURCHASER' };

/**
 * The endpoints that name a structure rather than a node take its side as a query param; the
 * server reads an absent one as the client's. Node and edge endpoints take the side from the node.
 */
const sideParams = (side) => (side ? { params: { side } } : {});

export async function getTree(dealId, side) {
  const { data } = await apiClient.get(path`/deals/${dealId}/ownership`, sideParams(side));
  return data;
}

export async function createNode(dealId, payload, side) {
  const { data } = await apiClient.post(path`/deals/${dealId}/ownership/nodes`, payload, sideParams(side));
  return data;
}

/**
 * Copies an owner from another of the firm's deals onto this one, with everyone beneath it: their
 * details, verification, documents and how they hold one another. Returns the new owner at the top.
 * Only the source id is sent; the server reads every value off the source itself.
 *
 * `source` is `{ sourceNodeId }` for an owner on a live deal, or `{ sourceVersionNodeId }` for one
 * found in an older verified version of a deal.
 */
export async function copyOwner(dealId, source, side) {
  const { data } = await apiClient.post(path`/deals/${dealId}/ownership/nodes/copy`, source, sideParams(side));
  return data;
}

export async function updateNode(dealId, nodeId, payload) {
  const { data } = await apiClient.patch(path`/deals/${dealId}/ownership/nodes/${nodeId}`, payload);
  return data;
}

/**
 * Grant a verification on one owner, or replace the one it already has.
 *
 * <p>Its own route rather than a field on updateNode: the byline the Verification tab renders is
 * only worth anything because the server writes it, so the decision cannot ride a patch.
 *
 * @param payload {{ outcome: 'VERIFIED' | 'VERIFIED_WITH_EXCEPTION', notes?: string }}
 *   `notes` is the reason, required by the server when the outcome is an exception and ignored
 *   otherwise - a plain verification clears any note an earlier exception left behind.
 */
export async function verifyNode(dealId, nodeId, payload) {
  const { data } = await apiClient.post(
    path`/deals/${dealId}/ownership/nodes/${nodeId}/verification`, payload,
  );
  return data;
}

export async function deleteNode(dealId, nodeId, { force = false } = {}) {
  await apiClient.delete(path`/deals/${dealId}/ownership/nodes/${nodeId}`, {
    params: force ? { force: true } : undefined,
  });
}

export async function createEdge(dealId, payload) {
  const { data } = await apiClient.post(path`/deals/${dealId}/ownership/edges`, payload);
  return data;
}

export async function updateEdge(dealId, edgeId, payload) {
  const { data } = await apiClient.patch(path`/deals/${dealId}/ownership/edges/${edgeId}`, payload);
  return data;
}

export async function deleteEdge(dealId, edgeId) {
  await apiClient.delete(path`/deals/${dealId}/ownership/edges/${edgeId}`);
}

/**
 * Sets the order one owner’s children are drawn in, or the top-level owners’ own order.
 *
 * <p>`parentNodeId: null` means the top of the chain, whose rows have no edge to carry a
 * position. `childNodeIds` must name the whole sibling group in its new order — the server
 * writes a dense 0..n-1 over all of them and refuses a partial list. Returns the whole tree.
 */
export async function reorder(dealId, { parentNodeId = null, childNodeIds }, side) {
  const { data } = await apiClient.post(path`/deals/${dealId}/ownership/order`, {
    parentNodeId, childNodeIds,
  }, sideParams(side));
  return data;
}


/**
 * Every deal this owner has been verified on, one row each, newest first. "The same owner" is a
 * copy made from the owner picker, which carries its source's identity. `versionNo` is set when they
 * are no longer on that deal: the row is from the newest verified version that has them. Only deals
 * the viewer may open are listed.
 *
 * @returns {Promise<Array<{ nodeId, dealId, dealReference, propertyAddress, branchId, branchName,
 *   verificationStatus, verifiedAt, verifiedByName, currentDeal, versionNo }>>}
 */
export async function getVerificationTrail(dealId, nodeId) {
  const { data } = await apiClient.get(path`/deals/${dealId}/ownership/nodes/${nodeId}/verification-trail`);
  return data;
}
