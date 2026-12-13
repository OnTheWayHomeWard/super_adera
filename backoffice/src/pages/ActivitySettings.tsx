import { Alert, Card, Descriptions, Spin, Tag, Typography } from "antd";
import { Link } from "react-router";
import { ConfirmButton, ErrorAlert, PageHeading, RoleGate, Time } from "../components/common";
import { api } from "../lib/client";
import { useApiQuery, useRefreshKeys } from "../lib/hooks";
import type { ActivityGlobal } from "../lib/types";

const REASON = { label: "Reason (staff only, written to the audit log)", minLength: 3, required: true, maxLength: 300 };

/** The global switch for activities. Everyone sees it; only a super admin can flip it. */
export function ActivitySettingsPage() {
  const global = useApiQuery<ActivityGlobal>(["activity-global"], "activity-settings/global");
  const refresh = useRefreshKeys();
  const set = async (killAll: boolean, reason: string) => {
    await api("activity-settings/global", { method: "PUT", body: { killAll, reason } });
    await refresh(["activity-global"]);
  };
  const g = global.data;

  return (
    <div>
      <PageHeading title="Activities" subtitle="Cards that mini apps show in the super app's Activity tab" />
      <Typography.Paragraph type="secondary">
        Each app's activities are switched on, limited and killed on its own page (Mini apps, then the app, then the Activities tab). This page has the one switch that stops activities for
        every app at once. User reports of cards are in <Link to="/activity-reports">Activity reports</Link>.
      </Typography.Paragraph>
      <ErrorAlert error={global.error} title="Could not load the global switch" />
      {global.isLoading && <Spin />}
      {g && (
        <Card title="Global kill" style={{ maxWidth: 760 }}>
          {g.killAll ? (
            <Alert
              type="error"
              showIcon
              style={{ marginBottom: 12 }}
              message={
                <span>
                  <Tag color="red">KILLED</Tag> All activities are stopped. Phones hide every card, from every app.
                </span>
              }
            />
          ) : (
            <Alert type="success" showIcon style={{ marginBottom: 12 }} message="Activities run normally. Each app follows its own settings." />
          )}
          <Descriptions size="small" column={1} bordered style={{ marginBottom: 12 }}>
            <Descriptions.Item label="Reason">{g.reason || "-"}</Descriptions.Item>
            <Descriptions.Item label="Changed by">{g.updatedBy || "-"}</Descriptions.Item>
            <Descriptions.Item label="Changed at">
              <Time value={g.updatedAt} />
            </Descriptions.Item>
          </Descriptions>
          <RoleGate ability="activities.global" fallback={<Typography.Text type="secondary">Only a super admin can change the global switch.</Typography.Text>}>
            {g.killAll ? (
              <ConfirmButton
                label="Turn all activities back on"
                size="middle"
                type="primary"
                title="Turn activities back on for every app?"
                okText="Turn back on"
                description="Phones show cards again at their next refresh, from apps whose own settings allow it. Apps killed one by one stay killed."
                reason={REASON}
                onConfirm={(reason) => set(false, reason)}
              />
            ) : (
              <ConfirmButton
                label="Stop all activities"
                size="middle"
                danger
                title="Stop activities for every app?"
                okText="Stop all activities"
                description={
                  <Alert
                    type="error"
                    showIcon
                    message="Every phone hides the whole Activity tab at its next refresh (usually within a minute). Use it for an incident that is not limited to one app. Each app's settings are kept."
                  />
                }
                reason={REASON}
                onConfirm={(reason) => set(true, reason)}
              />
            )}
          </RoleGate>
        </Card>
      )}
    </div>
  );
}
