/**
 * Builds a request address, encoding everything put into it. Use it for every address with an id:
 *
 *   apiClient.delete(path`/deals/${id}/cdd-delay`)
 *
 * An id often comes straight from the page's own URL, so it can hold anything a link can. Put in as
 * it stands, an id of `abc?x=` turns the address above into `DELETE /deals/abc`, which deletes the
 * deal instead of undoing its delay. Encoded, it names a deal that doesn't exist.
 */
export function path(strings, ...values) {
  return strings.reduce((out, text, i) => {
    const value = String(values[i - 1]);
    // Encoding leaves these alone, and the browser would resolve them as steps up the address.
    if (value === '.' || value === '..') throw new Error('Not a valid id');
    return out + encodeURIComponent(value) + text;
  });
}

/** Whether this could be a deal's public id: 12 characters, no 0, 1, i, l or o. Mirrors PublicIds.isWellFormed on the server. */
export const isDealId = (id) => /^[a-hjkmnp-z2-9]{12}$/.test(id ?? '');
