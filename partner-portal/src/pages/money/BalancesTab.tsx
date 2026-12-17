import { Alert, Card, Space, Table } from "antd";
import { AppName, Loadable, Money } from "../../components/common";
import { s } from "../../i18n";
import { formatDate } from "../../lib/format";
import { useApiQuery } from "../../lib/hooks";
import { useMe } from "../../auth/MeContext";
import { autoPayoutLine, feePercent, normalizeSummary } from "../../lib/money";
import { CURRENCIES, type BalanceRow } from "../../lib/types";
import { BalanceCards } from "../Home";
import { usePayoutAccounts } from "./PayoutAccountsTab";

export function useMoneySummary() {
  return useApiQuery<unknown>(["money", "summary"], "money/summary");
}

export function BalancesTab() {
  const q = useMoneySummary();
  const { me } = useMe();
  const accounts = usePayoutAccounts();
  const m = s.money;
  return (
    <Loadable q={q}>
      {(raw) => {
        const summary = normalizeSummary(raw);
        return (
          <Space direction="vertical" size="large" style={{ width: "100%" }}>
            <Alert
              type="info"
              showIcon
              message={m.autoNote}
              description={
                accounts.isPending || accounts.isError ? null : (
                  <ul style={{ margin: 0, paddingLeft: 18 }} data-testid="auto-payout-lines">
                    {CURRENCIES.filter((c) => summary.apps.some((r) => r.currency === c) || accounts.accounts.some((a) => a.currency === c)).map((c) => (
                      <li key={c}>{autoPayoutLine(summary, accounts.accounts, c, me.partner.kycStatus)}</li>
                    ))}
                  </ul>
                )
              }
            />
            <BalanceCards rows={summary.totals} />
            <Card title={s.apps.title}>
              <Table<BalanceRow>
                rowKey={(r) => `${r.appId}-${r.currency}`}
                dataSource={summary.apps}
                pagination={false}
                scroll={{ x: true }}
                columns={[
                  { title: s.common.app, dataIndex: "appId", render: (v: string) => <AppName appId={v} /> },
                  { title: s.common.currency, dataIndex: "currency" },
                  { title: m.available, render: (_, r) => <Money minor={r.available} currency={r.currency} strong /> },
                  { title: m.pending, render: (_, r) => <Money minor={r.pending} currency={r.currency} /> },
                  { title: m.nextRelease, render: (_, r) => formatDate(r.nextReleaseAt), responsive: ["md"] },
                  { title: m.inWithdrawal, render: (_, r) => <Money minor={r.reserved} currency={r.currency} /> },
                  { title: m.lifetimeGross, render: (_, r) => <Money minor={r.lifetimeGross} currency={r.currency} />, responsive: ["lg"] },
                  { title: m.fee, render: (_, r) => feePercent(r.feeBps), responsive: ["md"] },
                  { title: m.lifetimeFees, render: (_, r) => <Money minor={r.lifetimeFees} currency={r.currency} />, responsive: ["lg"] },
                  { title: m.lifetimePaidOut, render: (_, r) => <Money minor={r.lifetimePaidOut} currency={r.currency} />, responsive: ["lg"] },
                ]}
              />
            </Card>
          </Space>
        );
      }}
    </Loadable>
  );
}
