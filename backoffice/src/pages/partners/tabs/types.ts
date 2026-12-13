import type { Partner } from "../../../lib/types";

export interface PartnerTabProps {
  partner: Partner;
  /** Refetch the partner (and its lists) after a change. */
  reload: () => Promise<unknown>;
}
