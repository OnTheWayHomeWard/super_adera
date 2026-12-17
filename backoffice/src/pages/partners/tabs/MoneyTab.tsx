import { Card, Col, Row, Space, Typography } from "antd";
import { Link } from "react-router";
import { ErrorAlert } from "../../../components/common";
import { useApiQuery } from "../../../lib/hooks";
import { formatMinor, overviewOf } from "../../../lib/money";
import { partnerAppName } from "../../../lib/partners";
import type { PartnerTabProps } from "./types";

/** The partner's balances per app, and links to the money pages filtered to this partner. */
export function MoneyTab({ partner: p }: PartnerTabProps) {
  const overview = useApiQuery<unknown>(["money-overview"], "money/overview");
  const appIds = new Set((p.apps ?? []).map((a) => a.appId));
  const rows = overviewOf(overview.data).apps.filter((a) => appIds.has(a.appId) || a.partnerId === p.id);
  const appName = (id: string) => {
    const a = p.apps?.find((x) => x.appId === id);
    return a ? partnerAppName(a) : id.slice(0, 8);
  };
  const links = [
    { to: `/money/payments?partnerId=${p.id}`, label: "Payments", help: "Every card payment to this partner's apps." },
    { to: `/money/withdrawals?partnerId=${p.id}&tab=all`, label: "Payouts", help: "Money paid out to the partner: automatic payouts and withdrawal requests." },
    { to: `/money/payout-accounts?partnerId=${p.id}`, label: "Payout accounts", help: "Where the money goes: Stripe for USD, a bank for ETB." },
  ];
  return (
    <div style={{ maxWidth: 1000 }}>
      <Space wrap style={{ marginBottom: 12 }}>
        {links.map((l) => (
          <Card key={l.to} size="small" style={{ width: 300 }}>
            <Link to={l.to}>{l.label}</Link>
            <div>
              <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                {l.help}
              </Typography.Text>
            </div>
          </Card>
        ))}
      </Space>
      {p.kycStatus !== "VERIFIED" && (
        <Typography.Paragraph type="warning">KYC is {p.kycStatus}: the partner cannot ask for withdrawals until it is VERIFIED.</Typography.Paragraph>
      )}
      <ErrorAlert error={overview.error} title="Could not load the balances" />
      <Row gutter={[12, 12]}>
        {rows.map((r) => (
          <Col key={`${r.appId}-${r.currency}`} xs={24} md={12}>
            <Card size="small" title={`${appName(r.appId)} · ${r.currency}`}>
              <div>Available: {formatMinor(r.available, r.currency)}</div>
              <div>Pending (holding period): {formatMinor(r.pending, r.currency)}</div>
              <div>Reserved for withdrawals: {formatMinor(r.reserved, r.currency)}</div>
              <div>Paid out: {formatMinor(r.paidOut, r.currency)}</div>
              <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                Lifetime: gross {formatMinor(r.gross, r.currency)}, fees {formatMinor(r.fees, r.currency)}, net {formatMinor(r.net, r.currency)}
              </Typography.Text>
            </Card>
          </Col>
        ))}
      </Row>
      {!overview.isLoading && !overview.error && rows.length === 0 && <Typography.Paragraph type="secondary">No money yet for this partner's apps.</Typography.Paragraph>}
    </div>
  );
}
