import { Button, Select, Space, Table, Typography } from "antd";
import { useState } from "react";
import { Link } from "react-router";
import { ConfirmButton, ErrorAlert, RoleGate, StatusTag } from "../../../components/common";
import { api } from "../../../lib/client";
import { appLabel } from "../../../lib/format";
import { useAppLookup, usePartnerLookup } from "../../../lib/lookups";
import { appsTakenByOthers, partnerAppName, partnerName } from "../../../lib/partners";
import type { PartnerApp } from "../../../lib/types";
import type { PartnerTabProps } from "./types";

export function AppsTab({ partner: p, reload }: PartnerTabProps) {
  const apps = useAppLookup();
  const partners = usePartnerLookup();
  const [choice, setChoice] = useState<string | undefined>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const linked = new Set((p.apps ?? []).map((a) => a.appId));
  const takenElsewhere = appsTakenByOthers(partners.partners, p.id);
  const ownerOf = (appId: string) => partners.partners.find((x) => x.id !== p.id && x.apps?.some((a) => a.appId === appId));
  const appById = new Map(apps.apps.map((a) => [a.id, a]));

  const link = async () => {
    if (!choice) return;
    setBusy(true);
    setError(null);
    try {
      await api(`partners/${p.id}/apps/${choice}`, { method: "PUT" });
      setChoice(undefined);
      await reload();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div style={{ maxWidth: 1000 }}>
      <Typography.Paragraph type="secondary">
        A mini app belongs to at most one partner. The partner's people see and manage only the apps linked here (each person's role per app is chosen by the owner).
      </Typography.Paragraph>
      <RoleGate ability="write">
        <Space wrap style={{ marginBottom: 12 }}>
          <Select
            aria-label="App to link"
            showSearch
            optionFilterProp="label"
            placeholder="Choose a mini app to link"
            style={{ width: 360 }}
            value={choice}
            loading={apps.loading}
            onChange={setChoice}
            options={apps.apps
              .filter((a) => !linked.has(a.id))
              .map((a) => {
                const other = ownerOf(a.id);
                const taken = takenElsewhere.has(a.id) || (!!a.partnerId && a.partnerId !== p.id);
                return { value: a.id, label: `${appLabel(a, a.id)}${taken ? ` (belongs to ${other ? partnerName(other) : "another partner"})` : ""}`, disabled: taken };
              })}
          />
          <Button type="primary" disabled={!choice} loading={busy} onClick={link}>
            Link app
          </Button>
        </Space>
        <ErrorAlert error={error} title="Could not link the app" />
      </RoleGate>
      <Table<PartnerApp>
        size="small"
        rowKey="appId"
        pagination={false}
        dataSource={p.apps ?? []}
        locale={{ emptyText: "No apps linked yet." }}
        columns={[
          { title: "App", render: (_, a) => <Link to={`/apps/${a.appId}`}>{partnerAppName(a)}</Link> },
          { title: "Status", render: (_, a) => <StatusTag value={appById.get(a.appId)?.status} /> },
          {
            title: "",
            render: (_, a) => (
              <RoleGate ability="write">
                <ConfirmButton
                  label="Unlink"
                  danger
                  title={`Unlink ${partnerAppName(a)} from ${partnerName(p)}?`}
                  okText="Unlink"
                  description="The partner's people lose access to this app in the portal (its configuration, users, money and requests). The app itself keeps running. Money already earned stays in its balance."
                  onConfirm={async () => {
                    await api(`partners/${p.id}/apps/${a.appId}`, { method: "DELETE" });
                    await reload();
                  }}
                />
              </RoleGate>
            ),
          },
        ]}
      />
    </div>
  );
}
