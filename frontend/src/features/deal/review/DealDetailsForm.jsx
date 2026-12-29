import { useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import { useQueryClient } from '@tanstack/react-query';
import {
  Alert, Button, Collapse, FormControl, InputLabel, MenuItem, Select, Stack, TextField,
  Typography,
} from '@mui/material';
import SaveIcon from '@mui/icons-material/Save';
import { updateDeal, updateDealProperty } from '../../../api/deals.js';
import { AddressFinderField } from '../../../components/AddressFinderField.jsx';
import { CountrySelect } from '../../../components/CountrySelect.jsx';
import { RiskRatingChip } from '../../../components/RiskRatingChip.jsx';
import { useToast } from '../../../components/ToastProvider.jsx';
import { useCurrency } from '../../../dashboard/useCurrency.js';
import { useFirmCountry } from '../../../hooks/useFirmCountry.js';
import { PROPERTY_TYPES, reasonsForPropertyType } from '../../../data/propertyTypes.js';
import { RED_FLAGS } from '../../../data/redFlags.js';
import { REASONS_FOR_PURCHASE, SOURCES_OF_FUNDS } from '../../../data/purchaseAnswers.js';
import {
  buildDealDetailsPatch, buildPropertyPatch, dtoToForm,
} from '../create/dealDraftModel.js';
import { FieldGroup } from '../create/SectionShell.jsx';
import { TenureField } from '../create/TenureField.jsx';
import { MoneyField } from '../../../components/MoneyField.jsx';
import { YesNoField } from '../create/YesNoField.jsx';
import { tokens } from '../../../theme/theme.js';

/**
 * The deal record, open to edit.
 *
 * <p>The same questions the create form asks, minus the ones that are answered elsewhere on this
 * screen: the firm and branch (decided once, at creation) and everything about the client — the
 * ID scans, how they were met, the key contact. Those become the people in the ownership chain,
 * and asking them twice would be two places to disagree.
 *
 * <p>Saving writes the deal and the property and nothing else. The client record is deliberately
 * untouched: {@code clientType} is established by the ownership review, and the only thing that
 * keeps it that way is nobody sending one — the server would write one if it arrived.
 *
 * <p>One field is here and not on the create form: the key contact person. It picks from the
 * individuals on the ownership structure, and at creation there is no structure to pick from —
 * the broker types a name into section 4 instead, which is what {@code pocName} holds. This is
 * the compliance-side answer to the same question, naming a row rather than a spelling.
 */
export function DealDetailsForm({
  deal, dealId, form, setForm, dirty, onSaved, readOnly = false, individuals = [],
  // The drawer footer's slot, which Update (and any save error) is portalled into so it stays in
  // view however far down the form the reviewer is. Null leaves the actions out.
  actionsContainer = null,
  // Closes the drawer. Drawn beside Update, because this footer replaces the one that held Close.
  onClose,
}) {
  const qc = useQueryClient();
  const money = useCurrency();
  const { country: firmCountry } = useFirmCountry();
  const { showToast } = useToast();

  const [saving, setSaving] = useState(false);
  const [error, setError] = useState(null);

  // `form` is owned by the drawer, not by this component. The drawer's body is keyed on the tab
  // so each panel gets its entrance animation, which means this remounts every time the reviewer
  // looks at Notes — state held here would be wiped by the round trip.

  const setField = (key) => (eOrValue) => {
    const v = eOrValue?.target ? eOrValue.target.value : eOrValue;
    setForm((f) => ({ ...f, [key]: v }));
  };

  const setNested = (group, key) => (eOrValue) => {
    const v = eOrValue?.target ? eOrValue.target.value : eOrValue;
    setForm((f) => ({ ...f, [group]: { ...f[group], [key]: v } }));
  };

  /** The address field emits the whole property object at once. */
  const setProperty = (next) => {
    setForm((f) => ({ ...f, property: { ...f.property, ...next } }));
  };

  const propertyType = form.property.propertyType;
  const reasons = reasonsForPropertyType(propertyType);

  // A reason belongs to a property type, so one that no longer fits has to go. '' rather than
  // null: the API reads an empty string as "clear this" and would ignore null.
  useEffect(() => {
    if (!form.property.reasonForSelling) return;
    if (reasons.some((r) => r.value === form.property.reasonForSelling)) return;
    setNested('property', 'reasonForSelling')('');
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [propertyType]);

  /*
   * A deal record is filled in over time, so Update saves whatever has been typed.
   *
   * This used to refuse the save until every question the create wizard asks had an answer,
   * which meant a reviewer could not correct the address on a deal without first completing the
   * whole form. What is still missing is the Risk tab's business - it lists the unanswered
   * questions and will not let the rating be approved while any remain.
   *
   * The three below are different in kind. They are not blanks but contradictions, and the API
   * rejects each one: validateValuationRange throws on an inverted range, and UpdateDealRequest
   * caps months at 11 and years at 200. Letting the click through would trade an inline message
   * for a red banner from the server, so they still stop the save. Each is already shown where
   * it happens, by TenureField and by the range alert below.
   */
  const min = form.valuationMin === '' ? null : Number(form.valuationMin);
  const max = form.valuationMax === '' ? null : Number(form.valuationMax);
  const rangeInverted = min != null && max != null && max < min;
  const monthsOutOfRange = !form.ownershipTenureTbc && form.ownershipTenureMonths !== ''
    && Number(form.ownershipTenureMonths) > 11;
  const yearsOutOfRange = !form.ownershipTenureTbc && form.ownershipTenureYears !== ''
    && Number(form.ownershipTenureYears) > 200;
  const hasImpossibleValue = rangeInverted || monthsOutOfRange || yearsOutOfRange;

  const handleSave = async () => {
    if (hasImpossibleValue) {
      setError('Correct the highlighted values first — the server will not accept them.');
      return;
    }
    setSaving(true);
    setError(null);
    try {
      // Property first: the deal patch is answered with a fresh DealDto carrying the risk rating
      // the server has just re-derived, so it has to be the later of the two.
      await updateDealProperty(dealId, buildPropertyPatch(form));
      const dto = await updateDeal(dealId, buildDealDetailsPatch(form));
      // Seeded rather than refetched: the response is the same DealDto shape getDeal returns, so
      // the header chips and the property band update without a flash.
      qc.setQueryData(['deals', dealId], dto);
      // The notes thread is not touched from here: this form no longer carries the deal's
      // opening note, precisely so that saving these fields cannot rewrite it.
      // The prefix, not ['deals','list']: the dashboards keep their own deals queries and were
      // left stale by naming only the register's key.
      qc.invalidateQueries({ queryKey: ['deals'] });
      // The mirror of useOwnershipTree's invalidate, which busts the deal on every node write.
      // The traffic runs the other way too now: answering yes to a trust in the beneficial
      // ownership puts a TRUST node on the structure, and this form sits on top of the tree that
      // would otherwise go on showing the state before the answer.
      qc.invalidateQueries({ queryKey: ['ownership', dealId] });
      onSaved?.(dto);
      showToast({ severity: 'success', message: 'Deal updated' });
    } catch (e) {
      setError(e.response?.data?.message || 'Could not save these details');
    } finally {
      setSaving(false);
    }
  };

  return (
    <Stack spacing={3}>
      {readOnly && (
        <Alert severity="info" sx={{ py: 0.5 }}>
          Read-only — this deal is not open to changes from you.
        </Alert>
      )}

      {/* A disabled <fieldset> disables every control inside it natively, which reaches the
          address finder's own inputs without threading a prop through each one. */}
      <Stack
        spacing={3}
        component="fieldset"
        disabled={readOnly}
        sx={{ border: 0, p: 0, m: 0, minWidth: 0 }}
      >
        <FieldGroup title="Address">
          <AddressFinderField
            value={form.property}
            onChange={setProperty}
            country={form.property.country || firmCountry}
          />
        </FieldGroup>

        <FieldGroup title="Classification">
          <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2}>
            {/* disabled on each control below as well as on the fieldset: a fieldset only reaches
                native inputs, and MUI's Select and the pill fields are not native. */}
            <FormControl fullWidth required disabled={readOnly}>
              <InputLabel id="deal-property-type-label">Property type</InputLabel>
              <Select
                labelId="deal-property-type-label"
                label="Property type"
                value={propertyType || ''}
                onChange={setNested('property', 'propertyType')}
              >
                {PROPERTY_TYPES.map((t) => (
                  <MenuItem key={t.value} value={t.value}>{t.label}</MenuItem>
                ))}
              </Select>
            </FormControl>
            {/* A purchase asks why they are buying instead — see Section3Details. */}
            {form.clientRole === 'PURCHASER' ? (
              <FormControl fullWidth required disabled={readOnly}>
                <InputLabel id="deal-purchase-reason-label">Reason for purchase</InputLabel>
                <Select
                  labelId="deal-purchase-reason-label"
                  label="Reason for purchase"
                  value={form.reasonForPurchase}
                  onChange={setField('reasonForPurchase')}
                >
                  {REASONS_FOR_PURCHASE.map((r) => (
                    <MenuItem key={r.value} value={r.value}>{r.label}</MenuItem>
                  ))}
                </Select>
              </FormControl>
            ) : (
            <FormControl fullWidth required disabled={readOnly || !propertyType}>
              <InputLabel id="deal-reason-label">Reason for selling</InputLabel>
              <Select
                labelId="deal-reason-label"
                label="Reason for selling"
                // Clamped, not just cleared by the effect above: the effect runs after the
                // render that changed the type, and MUI warns about an out-of-range value in
                // the frame between the two.
                value={reasons.some((r) => r.value === form.property.reasonForSelling)
                  ? form.property.reasonForSelling
                  : ''}
                onChange={setNested('property', 'reasonForSelling')}
              >
                {reasons.map((r) => (
                  <MenuItem key={r.value} value={r.value}>{r.label}</MenuItem>
                ))}
              </Select>
            </FormControl>
            )}
          </Stack>
        </FieldGroup>

        <FieldGroup title="Transaction purpose">
          <TextField
            label="Transaction purpose"
            value={form.transactionPurpose}
            onChange={setField('transactionPurpose')}
            inputProps={{ maxLength: 4000 }}
            multiline
            minRows={3}
            fullWidth
            helperText="In your client's own words, as far as you can tell it."
          />
        </FieldGroup>

        <FieldGroup title="Compliance checks">
          <YesNoField
            label="Is there a trust involved in the beneficial ownership?"
            value={form.trustInvolved}
            onChange={setField('trustInvolved')}
            required
            disabled={readOnly}
          />
          {form.clientRole === 'PURCHASER' ? (
            <FormControl fullWidth required disabled={readOnly}>
              <InputLabel id="deal-source-of-funds-label">Source of funds</InputLabel>
              <Select
                labelId="deal-source-of-funds-label"
                label="Source of funds"
                value={form.sourceOfFunds}
                onChange={setField('sourceOfFunds')}
              >
                {SOURCES_OF_FUNDS.map((o) => (
                  <MenuItem key={o.value} value={o.value}>{o.label}</MenuItem>
                ))}
              </Select>
            </FormControl>
          ) : (
            <TenureField
              years={form.ownershipTenureYears}
              months={form.ownershipTenureMonths}
              onYearsChange={setField('ownershipTenureYears')}
              onMonthsChange={setField('ownershipTenureMonths')}
              tbc={form.ownershipTenureTbc}
              onTbcChange={setField('ownershipTenureTbc')}
              required
              disabled={readOnly}
            />
          )}
          <YesNoField
            label="Did you meet the client face to face and verify their original IDs?"
            help="Both halves matter — seeing someone is not the same as sighting their documents."
            value={form.faceToFaceIdVerified}
            onChange={setField('faceToFaceIdVerified')}
            required
            disabled={readOnly}
          />
          <CountrySelect
            label="Foreign exposure"
            value={form.foreignExposureCountry || null}
            onChange={(code) => setField('foreignExposureCountry')(code ?? '')}
            noneOption
            required
            disabled={readOnly}
          />
        </FieldGroup>

        <FieldGroup title="Key contact">
          <FormControl fullWidth disabled={readOnly || individuals.length === 0}>
            <InputLabel id="deal-key-contact-label">Key contact person</InputLabel>
            <Select
              labelId="deal-key-contact-label"
              label="Key contact person"
              // Clamped to what is actually on the structure: an owner removed since the
              // nomination leaves a stale id here for the frame before the server nulls it,
              // and MUI warns about a value that is not in the list.
              value={individuals.some((i) => String(i.id) === String(form.keyContactNodeId))
                ? String(form.keyContactNodeId)
                : ''}
              onChange={setField('keyContactNodeId')}
            >
              {individuals.map((i) => (
                <MenuItem key={i.id} value={String(i.id)}>{i.displayName}</MenuItem>
              ))}
            </Select>
          </FormControl>
          {individuals.length === 0 && (
            <Typography variant="caption" sx={{ color: tokens.muted }}>
              Add an individual to the ownership structure first — the key contact is chosen from
              the people already on this deal.
            </Typography>
          )}
        </FieldGroup>

        <FieldGroup title="Red flag">
          <YesNoField
            label="Is there a red flag on this deal?"
            value={form.redFlagPresent}
            onChange={setField('redFlagPresent')}
            required
            disabled={readOnly}
          />
          <Collapse in={form.redFlagPresent === true} unmountOnExit>
            <FormControl fullWidth disabled={readOnly}>
              <InputLabel id="deal-red-flag-label">Which red flag</InputLabel>
              <Select
                labelId="deal-red-flag-label"
                label="Which red flag"
                value={form.redFlag || ''}
                onChange={setField('redFlag')}
              >
                {RED_FLAGS.map((f) => (
                  <MenuItem key={f.value} value={f.value}>{f.label}</MenuItem>
                ))}
              </Select>
            </FormControl>
          </Collapse>
        </FieldGroup>

        <FieldGroup title="Appraised value">
          <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2}>
            <MoneyField
              label="Minimum value"
              value={form.valuationMin}
              onChange={setField('valuationMin')}
              currencyLabel={money.label}
            />
            <MoneyField
              label="Maximum value"
              value={form.valuationMax}
              onChange={setField('valuationMax')}
              currencyLabel={money.label}
              helperText={rangeInverted ? 'Must be at or above the minimum' : undefined}
            />
          </Stack>
        </FieldGroup>
      </Stack>

      {/* The server owns this — it is re-derived on every save, and shown here so the effect of
          the on-sold answer is visible where the answer is given. */}
      <Stack direction="row" spacing={1} alignItems="center">
        <Typography variant="caption" sx={{ color: tokens.muted }}>Risk rating</Typography>
        <RiskRatingChip rating={deal.riskRating} />
      </Stack>

      {/* Pinned to the drawer footer rather than at the end of the form: a long form should not
          have to be scrolled through to commit it. The error rides along, so a failed save is
          reported next to the button that was pressed rather than out of sight below. */}
      {!readOnly && actionsContainer && createPortal(
        <>
          {error && (
            <Alert severity="error" onClose={() => setError(null)} sx={{ mb: 1.5 }}>{error}</Alert>
          )}
          <Stack direction="row" spacing={1.5} justifyContent="flex-end">
            <Button variant="outlined" onClick={onClose} sx={{ flex: { xs: 1, sm: 'none' } }}>
              Close
            </Button>
            <Button
              variant="contained"
              // startIcon={<SaveIcon />}
              onClick={handleSave}
              // Not gated on the value checks above: a dead button the reviewer has to
              // reverse-engineer is worse than one that presses and says what is wrong.
              disabled={saving || !dirty}
              // The width holds steady while the label swaps to "Updating…".
              sx={{ flex: { xs: 1, sm: 'none' }, minWidth: 180 }}
            >
              {saving ? 'Updating…' : 'Update'}
            </Button>
          </Stack>
        </>,
        actionsContainer,
      )}
    </Stack>
  );
}
