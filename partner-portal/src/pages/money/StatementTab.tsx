import { DownloadOutlined } from "@ant-design/icons";
import { Alert, App, Button, Card, DatePicker, Select, Space, Table } from "antd";
import type { Dayjs } from "dayjs";
import { useState } from "react";
import { useMe } from "../../auth/MeContext";
import { ErrorBox, Money, useAppName } from "../../components/common";
import { label, s } from "../../i18n";
import { appsWith } from "../../lib/abilities";
import { apiBlob } from "../../lib/client";
import { toCsv } from "../../lib/csv";
import { describeError } from "../../lib/errors";
import { formatTime, fromMinor, saveBlob } from "../../lib/format";
import { useApiQuery } from "../../lib/hooks";
import { withRunningBalance } from "../../lib/money";
import { CURRENCIES, type Currency } from "../../lib/types";

export interface Balances {
  pending: number;
  available: number;
  reserved: number;
  paidOut: number;
  total: number;
}

export interface Line {
  key: string;
  at: string;
  kind: string;
  reference: string;
  changes: Partial<Balances>;
  balances: Balances;
}

const ZERO: Balances = { pending: 0, available: 0, reserved: 0, paidOut: 0, total: 0 };

function balancesOf(raw: unknown): Balances {
  const b = (raw ?? {}) as Partial<Balances>;
  const pending = b.pending ?? 0;
  const available = b.available ?? 0;
  const reserved = b.reserved ?? 0;
  return { pending, available, reserved, paidOut: b.paidOut ?? 0, total: b.total ?? pending + available + reserved };
}

/**
 * GET /money/statement. payment-service answers {opening, lines:[{at, kind, orderRef, paymentId, withdrawalId, memo, changes, balances}], closing}
 * (balances per account: pending, available, reserved, paidOut, total). A plain list of {amount|credit|debit, balance} is read too.
 */
export function statementLines(raw: unknown): { opening: Balances; closing: Balances; lines: Line[] } {
  const body = (Array.isArray(raw) ? { items: raw } : (raw ?? {})) as Record<string, unknown>;
  const list = (body.lines ?? body.items ?? []) as Record<string, unknown>[];
  if (list.length && list.every((l) => l.balances && typeof l.balances === "object")) {
    const lines = list.map((l, i) => ({
      key: `${l.at}-${i}`,
      at: String(l.at ?? ""),
      kind: String(l.kind ?? ""),
      reference: String(l.orderRef ?? l.reference ?? l.withdrawalId ?? l.paymentId ?? ""),
      changes: (l.changes ?? {}) as Partial<Balances>,
      balances: balancesOf(l.balances),
    }));
    const opening = body.opening && typeof body.opening === "object" ? balancesOf(body.opening) : ZERO;
    return { opening, closing: body.closing && typeof body.closing === "object" ? balancesOf(body.closing) : lines[lines.length - 1].balances, lines };
  }
  // simple ledger: one running balance (counted as "available")
  const openingNumber = typeof body.openingBalance === "number" ? body.openingBalance : 0;
  const simple = withRunningBalance(list as { credit?: number; debit?: number; amount?: number; balance?: number }[], openingNumber);
  const lines = simple.map((l, i) => {
    const raw = list[i];
    const delta = typeof l.credit === "number" || typeof l.debit === "number" ? (l.credit ?? 0) - (l.debit ?? 0) : (l.amount ?? 0);
    return {
      key: `${raw.at}-${i}`,
      at: String(raw.at ?? ""),
      kind: String(raw.kind ?? raw.description ?? ""),
      reference: String(raw.reference ?? raw.paymentId ?? raw.withdrawalId ?? ""),
      changes: { available: delta },
      balances: { ...ZERO, available: l.balance, total: l.balance },
    };
  });
  const opening = { ...ZERO, available: openingNumber, total: openingNumber };
  return { opening, closing: lines.length ? lines[lines.length - 1].balances : opening, lines };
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
      saveBlob(file.filename ?? `statement-${currency}.csv`, file.blob);
    } catch (e) {
      if (data?.lines.length) {
        const csv = toCsv(data.lines, [
          { header: "at", value: (l) => l.at },
          { header: "kind", value: (l) => l.kind },
          { header: "reference", value: (l) => l.reference },
          { header: "pendingChange", value: (l) => fromMinor(l.changes.pending ?? null, currency) },
          { header: "availableChange", value: (l) => fromMinor(l.changes.available ?? null, currency) },
          { header: "reservedChange", value: (l) => fromMinor(l.changes.reserved ?? null, currency) },
          { header: "paidOutChange", value: (l) => fromMinor(l.changes.paidOut ?? null, currency) },
          { header: "available", value: (l) => fromMinor(l.balances.available, currency) },
          { header: "total", value: (l) => fromMinor(l.balances.total, currency) },
        ]);
        saveBlob(`statement-${currency}.csv`, new Blob([csv], { type: "text/csv" }));
      } else {
        message.error(describeError(e));
      }
    } finally {
      setBusy(false);
    }
  };

  const change = (v: number | undefined) => (v ? <Money minor={v} currency={currency} /> : <span className="muted">-</span>);
  const totals = (b: Balances) => (
    <Space wrap size="large">
      <span>
        {st.availableCol}: <Money minor={b.available} currency={currency} strong />
      </span>
      <span>
        {st.pendingCol}: <Money minor={b.pending} currency={currency} />
      </span>
      <span>
        {st.reservedCol}: <Money minor={b.reserved} currency={currency} />
      </span>
      <span>
        {st.paidOutCol}: <Money minor={b.paidOut} currency={currency} />
      </span>
    </Space>
  );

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
        <Table<Line>
          rowKey="key"
          loading={q.isPending}
          dataSource={data?.lines ?? []}
          pagination={{ pageSize: 50, hideOnSinglePage: true }}
          scroll={{ x: true }}
          title={() => (
            <span>
              <strong>{st.opening}</strong> {data ? totals(data.opening) : null}
            </span>
          )}
          footer={() => (
            <span>
              <strong>{st.closing}</strong> {data ? totals(data.closing) : null}
            </span>
          )}
          columns={[
            { title: s.common.date, dataIndex: "at", render: formatTime },
            { title: st.line, dataIndex: "kind", render: (v: string) => label(st.kinds, v) },
            { title: st.reference, dataIndex: "reference", render: (v: string) => (v ? <code>{v.slice(0, 32)}</code> : "-"), responsive: ["md"] },
            { title: st.pendingCol, align: "right", render: (_, l) => change(l.changes.pending) },
            { title: st.availableCol, align: "right", render: (_, l) => change(l.changes.available) },
            { title: st.reservedCol, align: "right", render: (_, l) => change(l.changes.reserved), responsive: ["lg"] },
            { title: st.paidOutCol, align: "right", render: (_, l) => change(l.changes.paidOut), responsive: ["lg"] },
            { title: `${st.availableCol} (${st.balance})`, align: "right", render: (_, l) => <Money minor={l.balances.available} currency={currency} strong /> },
            { title: st.totalCol, align: "right", render: (_, l) => <Money minor={l.balances.total} currency={currency} />, responsive: ["md"] },
          ]}
        />
      )}
    </Card>
  );
}
