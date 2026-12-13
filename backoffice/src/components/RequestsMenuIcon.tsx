import { PullRequestOutlined } from "@ant-design/icons";
import { Badge } from "antd";
import { useApiQuery } from "../lib/hooks";
import { badgeCount, cursorPage } from "../lib/partners";

/** The Partner requests menu icon with the number of pending requests (first page only: "9+" when there are more). */
export function RequestsMenuIcon() {
  const q = useApiQuery<unknown>(["partner-requests", "open-count"], "partner-requests", { status: "PENDING" });
  const page = cursorPage(q.data);
  const count = badgeCount(page.items.length, !!page.nextCursor);
  return (
    <Badge count={count ?? 0} size="small" offset={[4, -2]} title={count ? `${count} pending` : undefined}>
      <PullRequestOutlined />
    </Badge>
  );
}
