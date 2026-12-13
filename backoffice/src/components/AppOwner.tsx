import { Typography } from "antd";
import { Link } from "react-router";
import { useApiQuery } from "../lib/hooks";
import { cursorPage, partnerName } from "../lib/partners";
import type { AppDetail, Partner } from "../lib/types";

/**
 * "Owned by <partner>" for an app page. Uses the partner the app answer names; otherwise asks partner-service for the
 * partner with this app (and checks the answer really lists the app, in case the filter is not supported).
 */
export function AppOwner({ detail }: { detail: AppDetail }) {
  const given = detail.partner ?? (detail.app.partnerId ? { id: detail.app.partnerId } : null);
  const q = useApiQuery<unknown>(["partners", "by-app", detail.app.id], "partners", { appId: detail.app.id }, { enabled: !given });
  if (given) {
    const name = given.name ?? given.legalName ?? null;
    return (
      <span>
        · Owned by <Link to={`/partners/${given.id}`}>{name || "its partner"}</Link>
      </span>
    );
  }
  if (q.isLoading || q.error) return null;
  const owner = cursorPage<Partner>(q.data).items.find((p) => p.apps?.some((a) => a.appId === detail.app.id));
  if (!owner) return <Typography.Text type="secondary">· No partner owns this app yet (link it on a partner's Apps tab).</Typography.Text>;
  return (
    <span>
      · Owned by <Link to={`/partners/${owner.id}`}>{partnerName(owner, owner.id)}</Link>
    </span>
  );
}
