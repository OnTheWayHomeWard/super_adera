import { Alert, Card, Space, Table } from "antd";
import { Field, ListText, Loadable } from "../../components/common";
import { RequestButton } from "../../components/RequestButton";
import { s } from "../../i18n";
import { formatMoney, limitText } from "../../lib/format";
import type { NotificationLimit, NotificationUsage } from "../../lib/types";
import { useMe } from "../../auth/MeContext";
import { can } from "../../lib/abilities";
import { useApiQuery } from "../../lib/hooks";
import { appFeeText, normalizeSummary } from "../../lib/money";
import { useAppConfig } from "./OverviewTab";

export function LimitsTab({ appId }: { appId: string }) {
  const q = useAppConfig(appId);
  const { me } = useMe();
  // the fee comes with the money summary (members who may read money)
  const summary = useApiQuery<unknown>(["money", "summary"], "money/summary", undefined, { enabled: can(me, appId, "money.read") });
  const l = s.apps.limits;
  const yesNo = (v: boolean | undefined) => (v ? s.common.yes : s.common.no);
  return (
    <Loadable q={q}>
      {(cfg) => {
        const usage = new Map<string, NotificationUsage>((cfg.notificationUsage ?? []).map((u) => [u.channel, u]));
        const a = cfg.activitySettings;
        const p = cfg.paymentSettings;
        const cur = p?.allowedCurrencies?.[0] ?? "USD";
        const fee = summary.data !== undefined ? appFeeText(normalizeSummary(summary.data), appId, p?.allowedCurrencies) : null;
        return (
          <Space direction="vertical" size="large" style={{ width: "100%" }}>
            <Card title={l.notifications} extra={<RequestButton appId={appId} type="NOTIFICATION_LIMITS" size="small" />}>
              <Table<NotificationLimit>
                size="small"
                rowKey="channel"
                pagination={false}
                dataSource={cfg.notificationLimits ?? []}
                scroll={{ x: true }}
                columns={[
                  { title: l.channel, dataIndex: "channel" },
                  { title: l.perUserPerDay, dataIndex: "maxPerUserPerDay", render: (v) => limitText(v, s.common.unlimited) },
                  { title: l.perDay, dataIndex: "maxPerDay", render: (v) => limitText(v, s.common.unlimited) },
                  { title: l.distinctUsersPerDay, dataIndex: "maxDistinctUsersPerDay", render: (v) => limitText(v, s.common.unlimited) },
                  { title: l.total, dataIndex: "maxTotal", render: (v) => limitText(v, s.common.unlimited) },
                  { title: l.today, render: (_, r) => r.usedToday ?? usage.get(r.channel)?.today ?? "-" },
                ]}
              />
            </Card>
            <Card title={l.activities} extra={<RequestButton appId={appId} type="ACTIVITY_SETTINGS" size="small" />}>
              {a ? (
                <>
                  {a.killed ? <Alert type="error" showIcon style={{ marginBottom: 12 }} message={l.killedByAdera} /> : null}
                  <Field name={l.enabled}>{yesNo(a.enabled)}</Field>
                  <Field name={l.allowedTypes}>
                    <ListText items={a.allowedTypes} />
                  </Field>
                  <Field name={l.maxCards}>{a.maxCards}</Field>
                  <Field name={l.maxHours}>{a.maxHours}</Field>
                  <Field name={l.minRefreshSeconds}>{a.minRefreshSeconds}</Field>
                  <Field name={l.maxCardBytes}>{a.maxCardBytes}</Field>
                  <Field name={l.feedUrl}>{a.feedUrl || s.common.notSet}</Field>
                  <Field name={l.answerUrl}>{a.answerUrl || s.common.notSet}</Field>
                </>
              ) : (
                <span className="muted">{s.common.notSet}</span>
              )}
            </Card>
            <Card title={l.payments} extra={<RequestButton appId={appId} type="PAYMENT_SETTINGS" size="small" />}>
              {p ? (
                <>
                  <Field name={l.allowedCurrencies}>
                    <ListText items={p.allowedCurrencies} />
                  </Field>
                  <Field name={l.minAmount}>{p.minAmountMinor === null || p.minAmountMinor === undefined ? s.common.unlimited : formatMoney(p.minAmountMinor, cur)}</Field>
                  <Field name={l.maxAmount}>{p.maxAmountMinor === null || p.maxAmountMinor === undefined ? s.common.unlimited : formatMoney(p.maxAmountMinor, cur)}</Field>
                  {fee ? (
                    <Field name={l.fee}>
                      <span data-testid="app-fee">{fee}</span>
                      <div className="muted">{l.feeHelp}</div>
                    </Field>
                  ) : null}
                </>
              ) : (
                <span className="muted">{s.common.notSet}</span>
              )}
            </Card>
          </Space>
        );
      }}
    </Loadable>
  );
}
