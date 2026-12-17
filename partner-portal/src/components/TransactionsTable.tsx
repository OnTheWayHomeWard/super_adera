import { DownloadOutlined } from "@ant-design/icons";
import { App, Button, DatePicker, Input, Select, Space, Table } from "antd";
import type { Dayjs } from "dayjs";
import { useState } from "react";
import { useNavigate } from "react-router";
import { useMe } from "../auth/MeContext";
import { label, s } from "../i18n";
import { appsWith } from "../lib/abilities";
import { apiBlob } from "../lib/client";
import { toCsv } from "../lib/csv";
import { describeError } from "../lib/errors";
import { formatTime, fromMinor, saveBlob } from "../lib/format";
import { usePagedQuery } from "../lib/hooks";
import { payoutPhrase } from "../lib/money";
import { CURRENCIES, type Transaction } from "../lib/types";
import { AppName, ErrorBox, LoadMore, Money, StatusTag, useAppName } from "./common";

const TX_STATUSES = ["SUCCEEDED", "PROCESSING", "CREATED", "FAILED", "REFUNDED", "EXPIRED"];

/** Columns of the CSV built in the browser when the server's export cannot be used. */
export function transactionsCsv(rows: Transaction[], appName: (id: string) => string): string {
  return toCsv(rows, [
    { header: "paymentId", value: (r) => r.paymentId },
    { header: "app", value: (r) => appName(r.appId) },
    { header: "orderRef", value: (r) => r.orderRef },
    { header: "status", value: (r) => r.status },
    { header: "currency", value: (r) => r.currency },
    { header: "amount", value: (r) => fromMinor(r.amount, r.currency) },
    { header: "fee", value: (r) => fromMinor(r.fee, r.currency) },
    { header: "net", value: (r) => fromMinor(r.net, r.currency) },
    { header: "method", value: (r) => r.method },
    { header: "card", value: (r) => (r.cardLast4 ? `${r.cardBrand ?? ""} ${r.cardLast4}`.trim() : "") },
    { header: "createdAt", value: (r) => r.createdAt },
    { header: "paidAt", value: (r) => r.paidAt },
    { header: "availableAt", value: (r) => r.availableAt },
    { header: "payoutId", value: (r) => r.withdrawalId },
    { header: "payout", value: (r) => r.payoutStatus ?? "" },
    { header: "payoutReference", value: (r) => r.payout?.reference ?? "" },
  ]);
}

export function TransactionsTable({ appId }: { appId?: string }) {
  const { me } = useMe();
  const { message } = App.useApp();
  const navigate = useNavigate();
  const appName = useAppName();
  const [app, setApp] = useState<string | undefined>(appId);
  const [currency, setCurrency] = useState<string | undefined>();
  const [status, setStatus] = useState<string | undefined>();
  const [range, setRange] = useState<[Dayjs | null, Dayjs | null] | null>(null);
  const [search, setSearch] = useState("");
  const [busy, setBusy] = useState(false);
  const query = {
    appId: appId ?? app,
    currency,
    status,
    from: range?.[0]?.startOf("day").toISOString(),
    to: range?.[1]?.endOf("day").toISOString(),
    q: search || undefined,
  };
  const q = usePagedQuery<Transaction>(["money", "transactions"], "money/transactions", query);

  const exportCsv = async () => {
    setBusy(true);
    try {
      const file = await apiBlob("money/transactions.csv", { query, headers: { Accept: "text/csv" } });
      saveBlob(file.filename ?? "transactions.csv", file.blob);
    } catch (e) {
      // the server export failed: save what is loaded on screen instead, and say so
      if (q.items.length) {
        saveBlob("transactions.csv", new Blob([transactionsCsv(q.items, appName)], { type: "text/csv" }));
      } else {
        message.error(describeError(e));
      }
    } finally {
      setBusy(false);
    }
  };

  return (
    <>
      <Space wrap style={{ marginBottom: 12 }}>
        {!appId && (
          <Select
            allowClear
            placeholder={s.common.allApps}
            style={{ minWidth: 180 }}
            value={app}
            onChange={setApp}
            options={appsWith(me, "money.read").map((id) => ({ value: id, label: appName(id) }))}
            aria-label={s.common.app}
          />
        )}
        <Select allowClear placeholder={s.common.currency} style={{ minWidth: 110 }} value={currency} onChange={setCurrency} options={CURRENCIES.map((c) => ({ value: c, label: c }))} aria-label={s.common.currency} />
        <Select allowClear placeholder={s.common.status} style={{ minWidth: 140 }} value={status} onChange={setStatus} options={TX_STATUSES.map((v) => ({ value: v, label: label(s.status, v) }))} aria-label={s.common.status} />
        <DatePicker.RangePicker value={range} onChange={(v) => setRange(v as [Dayjs | null, Dayjs | null] | null)} allowEmpty={[true, true]} />
        <Input.Search placeholder={s.money.tx.searchRef} allowClear onSearch={(v) => setSearch(v.trim())} style={{ width: 240 }} aria-label={s.money.tx.searchRef} />
        <Button icon={<DownloadOutlined />} onClick={exportCsv} loading={busy}>
          {s.common.downloadCsv}
        </Button>
      </Space>
      {q.isError ? (
        <ErrorBox error={q.error} retry={() => q.refetch()} />
      ) : (
        <>
          <Table<Transaction>
            rowKey="paymentId"
            loading={q.isPending}
            dataSource={q.items}
            pagination={false}
            scroll={{ x: true }}
            onRow={(r) => ({ onClick: () => navigate(`/money/transactions/${r.paymentId}`), style: { cursor: "pointer" } })}
            columns={[
              { title: s.common.date, dataIndex: "createdAt", render: formatTime },
              ...(appId ? [] : [{ title: s.common.app, dataIndex: "appId", render: (v: string) => <AppName appId={v} /> }]),
              { title: s.money.tx.orderRef, dataIndex: "orderRef", render: (v: string) => <code>{v}</code> },
              { title: s.money.tx.gross, render: (_: unknown, r: Transaction) => <Money minor={r.amount} currency={r.currency} /> },
              { title: s.money.tx.fee, render: (_: unknown, r: Transaction) => <Money minor={r.fee} currency={r.currency} />, responsive: ["md"] },
              { title: s.money.tx.net, render: (_: unknown, r: Transaction) => <Money minor={r.net} currency={r.currency} strong /> },
              { title: s.common.status, dataIndex: "status", render: (v: string) => <StatusTag status={v} /> },
              {
                title: s.money.payout.title,
                render: (_: unknown, r: Transaction) => (
                  <span>
                    {payoutPhrase(r)}
                    {r.payout?.reference ? <div className="muted" style={{ fontSize: 12 }}><code>{r.payout.reference}</code></div> : null}
                  </span>
                ),
                responsive: ["md"],
              },
            ]}
          />
          <LoadMore hasMore={Boolean(q.hasNextPage)} loading={q.isFetchingNextPage} onClick={() => q.fetchNextPage()} />
        </>
      )}
    </>
  );
}
