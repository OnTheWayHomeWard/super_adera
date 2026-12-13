import { Space, Table, Tag, Tooltip, Typography } from "antd";
import { ErrorAlert, StatusTag, Time } from "../../../components/common";
import { useApiQuery } from "../../../lib/hooks";
import { cursorPage, PARTNER_ROLE_HELP, partnerAppName } from "../../../lib/partners";
import type { PartnerMember } from "../../../lib/types";
import type { PartnerTabProps } from "./types";

const ROLE_COLOR: Record<string, string> = { OWNER: "gold", MANAGER: "blue", DEVELOPER: "purple", FINANCE: "green", VIEWER: "default" };

/** The company's people and their role per app. Read only: the owner manages the team in the partner portal. */
export function MembersTab({ partner: p }: PartnerTabProps) {
  const q = useApiQuery<unknown>(["partner-members", p.id], `partners/${p.id}/members`);
  const rows = cursorPage<PartnerMember>(q.data).items;
  const appName = (appId: string) => {
    const a = p.apps?.find((x) => x.appId === appId);
    return a ? partnerAppName(a) : appId.slice(0, 8);
  };
  return (
    <div>
      <Typography.Paragraph type="secondary">
        The owner adds their team in the partner portal and picks a role per person and per app. Staff can only read this list.
      </Typography.Paragraph>
      <Space size={[6, 6]} wrap style={{ marginBottom: 12 }}>
        {Object.entries(PARTNER_ROLE_HELP).map(([role, help]) => (
          <Tooltip key={role} title={help}>
            <Tag color={ROLE_COLOR[role]}>{role}</Tag>
          </Tooltip>
        ))}
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          (hover a role to see what it allows)
        </Typography.Text>
      </Space>
      <ErrorAlert error={q.error} title="Could not load the members" />
      <Table<PartnerMember>
        size="small"
        rowKey="id"
        loading={q.isLoading}
        pagination={false}
        dataSource={rows}
        scroll={{ x: "max-content" }}
        locale={{ emptyText: "Nobody yet." }}
        columns={[
          { title: "Name", render: (_, m) => m.name },
          { title: "Email", render: (_, m) => m.email },
          { title: "Phone", render: (_, m) => m.phone || "-" },
          { title: "Company role", render: (_, m) => <Tag color={m.role === "OWNER" ? "gold" : "default"}>{m.role}</Tag> },
          {
            title: "Role per app",
            render: (_, m) =>
              m.role === "OWNER" ? (
                <Typography.Text type="secondary">OWNER of every app</Typography.Text>
              ) : m.access?.length ? (
                <Space size={[4, 4]} wrap>
                  {m.access.map((a) => (
                    <Tag key={a.appId} color={ROLE_COLOR[a.role]}>
                      {appName(a.appId)}: {a.role}
                    </Tag>
                  ))}
                </Space>
              ) : (
                <Typography.Text type="secondary">no apps</Typography.Text>
              ),
          },
          { title: "Status", render: (_, m) => <StatusTag value={m.status ?? null} /> },
          { title: "Last sign-in", render: (_, m) => (m.lastSignInAt ? <Time value={m.lastSignInAt} /> : <Typography.Text type="secondary">never</Typography.Text>) },
        ]}
      />
    </div>
  );
}
