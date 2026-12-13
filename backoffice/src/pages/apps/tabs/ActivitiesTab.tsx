import { Alert, Button, Checkbox, Form, Input, InputNumber, Space, Spin, Switch, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { Link } from "react-router";
import { KillActivitiesButton, UnkillActivitiesButton } from "../../../components/ActivityKill";
import { applyApiError, ErrorAlert, RoleGate, Time, useCan } from "../../../components/common";
import {
  ACTIVITY_LIMITS,
  ACTIVITY_TYPE_HELP,
  activityFormValues,
  activitySettingsBody,
  activityState,
  activityUrlProblem,
  DROP_REASON_HELP,
  dropTotals,
  type ActivityFormValues,
  type ActivityLimitKey,
} from "../../../lib/activities";
import { api } from "../../../lib/client";
import { appLabel } from "../../../lib/format";
import { useApiQuery, useRefreshKeys } from "../../../lib/hooks";
import { ACTIVITY_TYPES, type ActivityDrop, type ActivityGlobal, type ActivitySettings } from "../../../lib/types";
import type { TabProps } from "./types";

const urlRule = { validator: (_: unknown, v: string) => (activityUrlProblem(v) ? Promise.reject(new Error(activityUrlProblem(v) ?? "")) : Promise.resolve()) };

export function ActivitiesTab({ detail, reload }: TabProps) {
  const appId = detail.app.id;
  const settings = useApiQuery<ActivitySettings>(["activity-settings", appId], `apps/${appId}/activity-settings`);
  const global = useApiQuery<ActivityGlobal>(["activity-global"], "activity-settings/global");
  const refresh = useRefreshKeys();
  const reloadAll = () => Promise.all([refresh(["activity-settings", appId]), reload()]);
  const granted = detail.capabilities.some((c) => c.capability === "activity.post" && c.state === "GRANTED");

  if (settings.isLoading) return <Spin />;
  return (
    <div>
      <Typography.Paragraph type="secondary">
        Activities are cards (questions and updates) this app shows its users in the super app's Activity tab. The app hosts the cards and the answers on its own server; Adera only decides
        whether the app may show them, which card types, and the limits. Every change is on the audit tab.
      </Typography.Paragraph>
      <ErrorAlert error={settings.error} title="Could not load the activity settings" />
      <ErrorAlert error={global.error} title="Could not load the global switch" />
      {global.data?.killAll && (
        <Alert
          type="error"
          showIcon
          style={{ marginBottom: 12 }}
          message="All activities are stopped for every app (global kill)."
          description={
            <span>
              Reason: {global.data.reason || "-"}. Nothing from this tab is shown to users until a super admin turns them back on in <Link to="/activities">Activities</Link>.
            </span>
          }
        />
      )}
      {settings.data && <StateBanner settings={settings.data} />}
      {settings.data && (
        <div style={{ marginBottom: 16 }}>
          {settings.data.killed ? (
            <UnkillActivitiesButton appId={appId} appName={appLabel(detail.app, appId)} onDone={reload} />
          ) : (
            <KillActivitiesButton appId={appId} appName={appLabel(detail.app, appId)} onDone={reload} />
          )}
        </div>
      )}
      {!granted && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message="This app does not have the activity.post capability."
          description={
            <span>
              Without it Adera hands out no tickets, so users see no cards from this app even when activities are on. Grant it on the <Link to={`/apps/${appId}?tab=capabilities`}>Capabilities tab</Link>.
            </span>
          }
        />
      )}
      {settings.data && <SettingsForm appId={appId} settings={settings.data} onSaved={reloadAll} />}
      <DropsTable appId={appId} />
    </div>
  );
}

function StateBanner({ settings }: { settings: ActivitySettings }) {
  const state = activityState(settings);
  if (state === "KILLED") {
    return (
      <Alert
        type="error"
        showIcon
        style={{ marginBottom: 12 }}
        message={
          <span>
            <Tag color="red">KILLED</Tag> Staff stopped this app's activities. Users see none of its cards, whatever the settings below say.
          </span>
        }
        description={
          <div>
            <div>Reason: {settings.killReason || "-"}</div>
            <div>
              By {settings.killedBy || "-"} at <Time value={settings.killedAt} />
            </div>
          </div>
        }
      />
    );
  }
  if (state === "ON") {
    return <Alert type="success" showIcon style={{ marginBottom: 12 }} message={<span><Tag color="green">On</Tag> Users who allowed it can see this app's cards (approved types only).</span>} />;
  }
  return <Alert type="info" showIcon style={{ marginBottom: 12 }} message={<span><Tag>Off</Tag> Activities are off for this app. Users see none of its cards.</span>} />;
}

function SettingsForm({ appId, settings, onSaved }: { appId: string; settings: ActivitySettings; onSaved: () => Promise<unknown> }) {
  const canWrite = useCan("write");
  const [form] = Form.useForm<ActivityFormValues>();
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const [saved, setSaved] = useState(false);

  const submit = async (values: ActivityFormValues) => {
    setBusy(true);
    setError(null);
    setSaved(false);
    try {
      await api(`apps/${appId}/activity-settings`, { method: "PUT", body: activitySettingsBody(values) });
      await onSaved();
      setSaved(true);
    } catch (e) {
      setError(e);
      applyApiError(form, e);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div style={{ maxWidth: 760, marginBottom: 24 }}>
      <Typography.Title level={5}>Settings</Typography.Title>
      {!settings.updatedAt && <Alert type="warning" showIcon style={{ marginBottom: 12 }} message="No activity settings saved yet. The form shows the defaults." />}
      <ErrorAlert error={error} />
      <Form form={form} layout="vertical" disabled={!canWrite} onFinish={submit} initialValues={activityFormValues(settings)}>
        <Form.Item label="Activities enabled" name="enabled" valuePropName="checked" extra="Off: users see none of this app's cards. Use Kill below for an emergency stop with a reason.">
          <Switch />
        </Form.Item>
        <Form.Item label="Approved card types" name="allowedTypes" extra="The phone drops a card of any other type. Untick a type to stop only that kind of card.">
          <Checkbox.Group style={{ width: "100%" }}>
            <Space direction="vertical" size={4}>
              {ACTIVITY_TYPES.map((t) => (
                <Checkbox key={t} value={t}>
                  <code>{t}</code> <Typography.Text type="secondary">{ACTIVITY_TYPE_HELP[t]}</Typography.Text>
                </Checkbox>
              ))}
            </Space>
          </Checkbox.Group>
        </Form.Item>
        <Space size="large" align="start" wrap>
          {(Object.keys(ACTIVITY_LIMITS) as ActivityLimitKey[]).map((key) => {
            const f = ACTIVITY_LIMITS[key];
            return (
              <Form.Item key={key} label={f.label} name={key} extra={f.help} style={{ width: 220 }} rules={[{ required: true, message: `Enter ${f.min} to ${f.max}` }]}>
                <InputNumber min={f.min} max={f.max} precision={0} style={{ width: 160 }} />
              </Form.Item>
            );
          })}
        </Space>
        <Form.Item label="Feed URL" name="feedUrl" rules={[urlRule]} extra="Where the phone fetches this user's cards (GET). https, on the app's own domain.">
          <Input placeholder="https://partner.example/adera/activities" maxLength={500} />
        </Form.Item>
        <Form.Item label="Answer URL" name="answerUrl" rules={[urlRule]} extra="Where the phone sends the user's answer (POST). https, on the app's own domain.">
          <Input placeholder="https://partner.example/adera/activities/answer" maxLength={500} />
        </Form.Item>
        <RoleGate ability="write" fallback={<Typography.Text type="secondary">Your role can view these settings but not change them.</Typography.Text>}>
          <Space>
            <Button type="primary" htmlType="submit" loading={busy}>
              Save activity settings
            </Button>
            {saved && <Typography.Text type="success">Saved</Typography.Text>}
          </Space>
        </RoleGate>
      </Form>
    </div>
  );
}

function DropsTable({ appId }: { appId: string }) {
  const drops = useApiQuery<ActivityDrop[]>(["activity-drops", appId], `apps/${appId}/activity-drops`, { days: 7 });
  const rows = drops.data ?? [];
  const totals = dropTotals(rows);
  return (
    <div>
      <Typography.Title level={5}>Dropped cards (last 7 days)</Typography.Title>
      <Typography.Paragraph type="secondary">
        Cards phones refused to show, counted per day and reason. Phones send counts only, never who saw what. A high count usually means the partner's feed breaks a rule.
      </Typography.Paragraph>
      <ErrorAlert error={drops.error} title="Could not load the dropped cards" />
      {totals.length > 0 && (
        <Space wrap style={{ marginBottom: 8 }}>
          {totals.map((t) => (
            <Tag key={t.reason}>
              {t.reason}: {t.count}
            </Tag>
          ))}
        </Space>
      )}
      <Table<ActivityDrop>
        size="small"
        rowKey={(r) => `${r.day}-${r.reason}`}
        loading={drops.isLoading}
        pagination={false}
        dataSource={rows}
        locale={{ emptyText: "No dropped cards in the last 7 days." }}
        columns={[
          { title: "Day (UTC)", dataIndex: "day", className: "nowrap" },
          { title: "Reason", dataIndex: "reason", render: (v: string) => <code>{v}</code> },
          { title: "What it means", render: (_, r) => DROP_REASON_HELP[r.reason] ?? "-" },
          { title: "Cards", dataIndex: "count", align: "right" as const },
        ]}
      />
    </div>
  );
}
