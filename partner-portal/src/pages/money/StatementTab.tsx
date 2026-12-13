import { DownloadOutlined } from "@ant-design/icons";
import { Alert, App, Button, Card, DatePicker, Select, Space, Table } from "antd";
import type { Dayjs } from "dayjs";
import { useState } from "react";
import { useMe } from "../../auth/MeContext";
import { ErrorBox, Money, useAppName } from "../../components/common";
import { s } from "../../i18n";
import { appsWith } from "../../lib/abilities";
import { apiBlob } from "../../lib/client";
import { toCsv } from "../../lib/csv";
import { describeError } from "../../lib/errors";
import { formatTime, fromMinor, saveBlob } from "../../lib/format";
import { useApiQuery } from "../../lib/hooks";
import { withRunningBalance } from "../../lib/money";
import { CURRENCIES, type Currency, type StatementLine } from "../../lib/types";

/** GET /money/statement: a bare list, or {items|lines, openingBalance}. */
export function statementLines(raw: unknown): { opening: number; lines: (StatementLine & { balance: number })[] } {
  const body = (Array.isArray(raw) ? { items: raw } : (raw ?? {})) as { items?: StatementLine[]; lines?: StatementLine[]; openingBalance?: number };
  const opening = typeof body.openingBalance === "number" ? body.openingBalance : 0;
  return { opening, lines: withRunningBalance(body.items ?? body.lines ?? [], opening) };
}

function credit(l: StatementLine): number | null {
  if (typeof l.credit === "number") return l.credit || null;
  return typeof l.amount === "number" && l.amount > 0 ? l.amount : null;
}
function debit(l: StatementLine): number | null {
  if (typeof l.debit === "number") return l.debit || null;
  return typeof l.amount === "number" && l.amount < 0 ? -l.amount : null;
}

export function StatementTab() {
  const { me } = useMe();
  const { message } = App.useApp();
  const appName = useAppName();
  const apps = appsWith(me, "money.read");
  const [appId, setAppId] = useState<string | undefined>(apps.length === 1 ? apps[0] : undefined);
  const [currency, setCurrency] = useState<Currency>("USD");
  const [range, setRange] = useState<[Dayjs | null, Dayjs | null] | null>(null);
  const [busy, setBusy] = useState(false);
  const query = { appId, currency, from: range?.[0]?.startOf("day").toISOString(), to: range?.[1]?.endOf("day").toISOString() };
  const q = useApiQuery<unknown>(["money", "statement"], "money/statement", query, { enabled: Boolean(appId) });
  const data = q.data !== undefined ? statementLines(q.data) : null;
  const st = s.money.statement;

  const exportCsv = async () => {
    setBusy(true);
    try {
      const file = await apiBlob("money/statement.csv", { query, headers: { Accept: "text/csv" } });
      saveBlob(file.filename ?? "statement.csv", file.blob);
    } catch (e) {
      if (data?.lines.length) {
        const csv = toCsv(data.lines, [
          { header: "at", value: (l) => l.at },
          { header: "description", value: (l) => l.description ?? l.kind },
          { header: "reference", value: (l) => l.reference ?? l.paymentId ?? l.withdrawalId },
          { header: "in", value: (l) => fromMinor(credit(l), currency) },
          { header: "out", value: (l) => fromMinor(debit(l), currency) },
          { header: "balance", value: (l) => fromMinor(l.balance, currency) },
        ]);
        saveBlob("statement.csv", new Blob([csv], { type: "text/csv" }));
      } else {
        message.error(describeError(e));
      }
    } finally {
      setBusy(false);
    }
  };

  return (
    <Card>
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={st.intro} />
      <Space wrap style={{ marginBottom: 12 }}>
        <Select placeholder={s.requests.chooseApp} style={{ minWidth: 200 }} value={appId} onChange={setAppId} options={apps.map((id) => ({ value: id, label: appName(id) }))} aria-label={s.common.app} />
        <Select style={{ minWidth: 100 }} value={currency} onChange={setCurrency} options={CURRENCIES.map((c) => ({ value: c, label: c }))} aria-label={s.common.currency} />
        <DatePicker.RangePicker value={range} onChange={(v) => setRange(v as [Dayjs | null, Dayjs | null] | null)} allowEmpty={[true, true]} />
        <Button icon={<DownloadOutlined />} disabled={!appId} loading={busy} onClick={exportCsv}>
          {s.common.downloadCsv}
        </Button>
      </Space>
      {!appId ? (
        <span className="muted">{st.pickApp}</span>
      ) : q.isError ? (
        <ErrorBox error={q.error} retry={() => q.refetch()} />
      ) : (
        <Table<StatementLine & { balance: number }>
          rowKey={(l, i) => l.id ?? `${l.at}-${i}`}
          loading={q.isPending}
          dataSource={data?.lines ?? []}
          pagination={{ pageSize: 50, hideOnSinglePage: true }}
          scroll={{ x: true }}
          title={() => (
            <span>
              {st.opening}: <Money minor={data?.opening ?? 0} currency={currency} />
            </span>
          )}
          columns={[
            { title: s.common.date, dataIndex: "at", render: formatTime },
            { title: st.line, render: (_, l) => l.description ?? l.kind ?? "-" },
            { title: s.money.withdrawals.reference, render: (_, l) => <code>{(l.reference ?? l.paymentId ?? l.withdrawalId ?? "").slice(0, 24) || "-"}</code>, responsive: ["md"] },
            { title: st.credit, align: "right", render: (_, l) => (credit(l) ? <Money minor={credit(l)} currency={currency} /> : "") },
            { title: st.debit, align: "right", render: (_, l) => (debit(l) ? <Money minor={debit(l)} currency={currency} /> : "") },
            { title: st.balance, align: "right", render: (_, l) => <Money minor={l.balance} currency={currency} strong /> },
          ]}
        />
      )}
    </Card>
  );
}
