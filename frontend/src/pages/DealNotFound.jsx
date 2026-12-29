import { NotFoundPage } from './NotFoundPage.jsx';

/** A deal that is missing, that this viewer may not see, or whose address names no deal at all. */
export function DealNotFound() {
  return (
    <NotFoundPage
      embedded
      title="Deal not found"
      message="This deal doesn't exist, or you don't have access to it."
    />
  );
}
