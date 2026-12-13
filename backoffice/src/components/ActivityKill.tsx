import { Alert } from "antd";
import { api } from "../lib/client";
import { useRefreshKeys } from "../lib/hooks";
import { ConfirmButton, RoleGate } from "./common";

const REASON = { label: "Reason (staff only, written to the audit log)", minLength: 3, required: true, maxLength: 300 };

/** Emergency stop for one app's activities (ADMIN and up). Calls POST /apps/{appId}/activities/kill. */
export function KillActivitiesButton({
  appId,
  appName,
  label = "Kill activities",
  size = "middle",
  onDone,
}: {
  appId: string;
  appName: string;
  label?: string;
  size?: "small" | "middle";
  onDone?: () => Promise<unknown> | void;
}) {
  const refresh = useRefreshKeys();
  const kill = async (reason: string) => {
    await api(`apps/${appId}/activities/kill`, { method: "POST", body: { reason } });
    await refresh(["activity-settings", appId], ["app", appId]);
    await onDone?.();
  };
  return (
    <RoleGate ability="write">
      <ConfirmButton
        label={label}
        danger
        size={size}
        title={`Kill activities for ${appName}?`}
        okText="Kill activities"
        description={
          <Alert
            type="error"
            showIcon
            message="Adera stops issuing tickets for this app now. Every phone deletes its cards at its next refresh (usually within a minute). The settings are kept, so Unkill brings them back."
          />
        }
        reason={REASON}
        onConfirm={kill}
      />
    </RoleGate>
  );
}

/** Lifts the stop. Calls POST /apps/{appId}/activities/unkill. */
export function UnkillActivitiesButton({ appId, appName, onDone }: { appId: string; appName: string; onDone?: () => Promise<unknown> | void }) {
  const refresh = useRefreshKeys();
  const unkill = async (reason: string) => {
    await api(`apps/${appId}/activities/unkill`, { method: "POST", body: { reason } });
    await refresh(["activity-settings", appId], ["app", appId]);
    await onDone?.();
  };
  return (
    <RoleGate ability="write">
      <ConfirmButton
        label="Unkill activities"
        size="middle"
        title={`Turn activities back on for ${appName}?`}
        okText="Unkill"
        description="Users who allowed it see this app's cards again at their next refresh, if activities are enabled in the settings. Check the reports first."
        reason={REASON}
        onConfirm={unkill}
      />
    </RoleGate>
  );
}
