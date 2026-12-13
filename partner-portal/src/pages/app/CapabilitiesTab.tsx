import { Alert, Space, Table, Tag } from "antd";
import { Loadable, StatusTag } from "../../components/common";
import { RequestButton } from "../../components/RequestButton";
import { s } from "../../i18n";
import { i18nText } from "../../lib/format";
import { useApiQuery } from "../../lib/hooks";
import type { Capability } from "../../lib/types";

export function useCapabilities(appId: string) {
  return useApiQuery<Capability[]>(["apps", appId, "capabilities"], `apps/${appId}/capabilities`);
}

export function CapabilitiesTab({ appId }: { appId: string }) {
  const q = useCapabilities(appId);
  const c = s.apps.caps;
  return (
    <>
      <Alert type="info" showIcon style={{ marginBottom: 16 }} message={c.intro} />
      <Loadable q={q}>
        {(rows) => (
          <Table<Capability>
            rowKey="key"
            dataSource={rows}
            pagination={false}
            scroll={{ x: true }}
            columns={[
              {
                title: c.capability,
                render: (_, r) => (
                  <Space direction="vertical" size={0}>
                    <strong>{r.label}</strong>
                    <span className="muted">
                      {r.key}
                      {r.sensitive ? (
                        <Tag color="orange" style={{ marginLeft: 8 }}>
                          {c.sensitive}
                        </Tag>
                      ) : null}
                    </span>
                  </Space>
                ),
              },
              { title: c.group, dataIndex: "group", responsive: ["md"] },
              { title: c.state, dataIndex: "state", render: (v: string) => <StatusTag status={v} /> },
              { title: c.reason, render: (_, r) => i18nText(r.purpose) || "-" },
              {
                title: "",
                render: (_, r) =>
                  r.state === "GRANTED" ? (
                    <RequestButton appId={appId} type="CAPABILITY_REVOKE" extra={{ capability: r.key }} text={c.requestRevoke} size="small" />
                  ) : (
                    <RequestButton appId={appId} type="CAPABILITY_GRANT" extra={{ capability: r.key }} text={c.request} size="small" primary />
                  ),
              },
            ]}
          />
        )}
      </Loadable>
    </>
  );
}
