import { Alert, Card, Empty, Space } from "antd";
import { ErrorBox } from "../../components/common";
import { TransactionsTable } from "../../components/TransactionsTable";
import { fill, s } from "../../i18n";
import { useApiQuery } from "../../lib/hooks";
import { appFeeText, normalizeSummary } from "../../lib/money";
import { BalanceCards } from "../Home";

export function AppMoneyTab({ appId }: { appId: string }) {
  const q = useApiQuery<unknown>(["money", "summary"], "money/summary");
  const summary = q.data !== undefined ? normalizeSummary(q.data) : undefined;
  const rows = summary ? summary.apps.filter((r) => r.appId === appId) : [];
  const fee = appFeeText(summary, appId);
  return (
    <Space direction="vertical" size="large" style={{ width: "100%" }}>
      <Alert type="info" showIcon message={s.money.holdNote} description={fee ? <span data-testid="app-fee">{fill(s.money.appFee, { fees: fee })}</span> : undefined} />
      {q.isError ? <ErrorBox error={q.error} retry={() => q.refetch()} compact /> : rows.length ? <BalanceCards rows={rows} /> : <Empty description={s.common.noData} />}
      <Card title={s.money.tabs.transactions}>
        <TransactionsTable appId={appId} />
      </Card>
    </Space>
  );
}
