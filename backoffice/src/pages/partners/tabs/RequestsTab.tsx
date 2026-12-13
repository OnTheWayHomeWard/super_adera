import { Segmented, Space, Typography } from "antd";
import { useState } from "react";
import { Link } from "react-router";
import { REQUEST_STATUS_FILTERS } from "../../../lib/partners";
import { RequestTable } from "../../partnerRequests/RequestList";
import type { PartnerTabProps } from "./types";

export function RequestsTab({ partner: p }: PartnerTabProps) {
  const [status, setStatus] = useState("ANY");
  return (
    <div>
      <Space wrap style={{ marginBottom: 12 }}>
        <Segmented aria-label="Status" value={status} options={REQUEST_STATUS_FILTERS} onChange={(v) => setStatus(String(v))} />
        <Typography.Text type="secondary">
          Open one to read it, reply and decide. <Link to={`/partner-requests?partnerId=${p.id}`}>Open in the requests queue</Link>
        </Typography.Text>
      </Space>
      <RequestTable status={status} partnerId={p.id} showPartner={false} />
    </div>
  );
}
