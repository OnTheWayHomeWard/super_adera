import { DeleteOutlined, MailOutlined, MinusCircleOutlined, PlusOutlined } from "@ant-design/icons";
import { Alert, App, Button, Card, Collapse, Form, Input, Modal, Popconfirm, Select, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { useMe } from "../auth/MeContext";
import { ErrorBox, Forbidden, PageHeader, RoleTag, StatusTag, useAppName } from "../components/common";
import { fill, label, s } from "../i18n";
import { isOwner, isSuspended } from "../lib/abilities";
import { ApiError, describeError } from "../lib/errors";
import { formatTime } from "../lib/format";
import { useApiMutation, useApiQuery } from "../lib/hooks";
import { accessProblem, memberIdOf, phoneProblem, teamList } from "../lib/team";
import { MEMBER_ROLES, type AppRole, type TeamMember } from "../lib/types";

export function TeamPage() {
  const { me } = useMe();
  const { message } = App.useApp();
  const appName = useAppName();
  const q = useApiQuery<unknown>(["team"], "team", undefined, { enabled: isOwner(me) });
  const [editing, setEditing] = useState<TeamMember | "new" | null>(null);
  const remove = useApiMutation<unknown, string>((id) => ({ path: `team/${id}`, method: "DELETE" }), [["team"]]);
  const resend = useApiMutation<unknown, string>((id) => ({ path: `team/${id}/resend-invite`, method: "POST" }));
  const t = s.team;
  if (!isOwner(me)) return <Forbidden text={t.ownerOnly} />;
  const writable = !isSuspended(me);

  return (
    <>
      <PageHeader
        title={t.title}
        extra={
          writable ? (
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing("new")}>
              {t.add}
            </Button>
          ) : null
        }
      />
      <Typography.Paragraph type="secondary">{t.intro}</Typography.Paragraph>
      <RoleGuide />
      <Card style={{ marginTop: 16 }}>
        {q.isError ? (
          <ErrorBox error={q.error} retry={() => q.refetch()} />
        ) : (
          <Table<TeamMember>
            rowKey={(m) => memberIdOf(m) || m.email}
            loading={q.isPending}
            dataSource={teamList(q.data)}
            pagination={false}
            scroll={{ x: true }}
            columns={[
              {
                title: t.name,
                render: (_, m) => (
                  <Space direction="vertical" size={0}>
                    <strong>{m.name}</strong>
                    <span className="muted">{m.email}</span>
                    {m.phone ? <span className="muted">{m.phone}</span> : null}
                  </Space>
                ),
              },
              {
                title: t.access,
                render: (_, m) =>
                  m.role === "OWNER" ? (
                    <Space>
                      <RoleTag role="OWNER" /> <span className="muted">{t.ownerRow}</span>
                    </Space>
                  ) : (
                    <Space wrap size={4}>
                      {(m.access ?? []).map((a) => (
                        <Tag key={a.appId}>
                          {appName(a.appId)}: {label(s.roles, a.role)}
                        </Tag>
                      ))}
                    </Space>
                  ),
              },
              { title: s.common.status, dataIndex: "status", render: (v: string | undefined) => (v ? <StatusTag status={v} /> : "-") },
              { title: t.lastSignIn, dataIndex: "lastSignInAt", render: formatTime, responsive: ["md"] },
              {
                title: "",
                render: (_, m) =>
                  m.role === "OWNER" || !writable ? null : (
                    <Space wrap>
                      <Button size="small" onClick={() => setEditing(m)}>
                        {t.edit}
                      </Button>
                      <Button
                        size="small"
                        icon={<MailOutlined />}
                        loading={resend.isPending && resend.variables === memberIdOf(m)}
                        onClick={() =>
                          resend.mutateAsync(memberIdOf(m)).then(
                            () => message.success(t.resent),
                            (e) => message.error(describeError(e)),
                          )
                        }
                      >
                        {t.resend}
                      </Button>
                      <Popconfirm
                        title={fill(t.removeConfirm, { name: m.name || m.email })}
                        okText={s.common.remove}
                        okButtonProps={{ danger: true }}
                        cancelText={s.common.cancel}
                        onConfirm={() =>
                          remove.mutateAsync(memberIdOf(m)).then(
                            () => message.success(t.removed),
                            (e) => message.error(describeError(e)),
                          )
                        }
                      >
                        <Button size="small" danger icon={<DeleteOutlined />}>
                          {s.common.remove}
                        </Button>
                      </Popconfirm>
                    </Space>
                  ),
              },
            ]}
          />
        )}
      </Card>
      {editing ? <MemberModal member={editing === "new" ? null : editing} onClose={() => setEditing(null)} /> : null}
    </>
  );
}

function RoleGuide() {
  return (
    <Collapse
      items={[
        {
          key: "roles",
          label: s.team.rolesTitle,
          children: (
            <ul style={{ margin: 0, paddingLeft: 18 }}>
              {MEMBER_ROLES.map((r) => (
                <li key={r}>
                  <strong>{label(s.roles, r)}</strong>: {s.roleHelp[r]}
                </li>
              ))}
            </ul>
          ),
        },
      ]}
    />
  );
}

interface MemberForm {
  name: string;
  email: string;
  phone?: string;
  access: { appId?: string; role?: AppRole }[];
}

function MemberModal({ member, onClose }: { member: TeamMember | null; onClose: () => void }) {
  const { me } = useMe();
  const { message } = App.useApp();
  const appName = useAppName();
  const [form] = Form.useForm<MemberForm>();
  const [error, setError] = useState<string | null>(null);
  const t = s.team;
  const save = useApiMutation<TeamMember, MemberForm>(
    (v) => {
      const body = {
        name: v.name.trim(),
        ...(v.phone?.trim() ? { phone: v.phone.replace(/[\s-]/g, "") } : member ? { phone: null } : {}),
        access: v.access.filter((a) => a.appId && a.role),
      };
      return member ? { path: `team/${memberIdOf(member)}`, method: "PATCH", body } : { path: "team", method: "POST", body: { ...body, email: v.email.trim().toLowerCase() } };
    },
    [["team"]],
  );

  const submit = async (v: MemberForm) => {
    setError(null);
    const problem = accessProblem(v.access);
    if (problem) {
      setError(problem);
      return;
    }
    try {
      await save.mutateAsync(v);
      message.success(member ? t.updated : t.addedMsg);
      onClose();
    } catch (e) {
      if (e instanceof ApiError) {
        form.setFields(Object.entries(e.fields).filter(([k]) => ["name", "email", "phone"].includes(k)).map(([name, msg]) => ({ name: name as "name", errors: [msg] })));
      }
      setError(describeError(e));
    }
  };

  return (
    <Modal open title={member ? `${t.edit}: ${member.name}` : t.add} onCancel={onClose} onOk={() => form.submit()} okText={s.common.save} confirmLoading={save.isPending} width={640} destroyOnHidden>
      <Form
        form={form}
        layout="vertical"
        requiredMark={false}
        onFinish={submit}
        initialValues={member ? { name: member.name, email: member.email, phone: member.phone ?? "", access: member.access?.length ? member.access : [{}] } : { access: [{}] }}
      >
        <Form.Item name="name" label={t.name} rules={[{ required: true, whitespace: true, message: s.requests.validation.required }, { max: 120 }]}>
          <Input autoComplete="off" />
        </Form.Item>
        <Form.Item
          name="email"
          label={t.email}
          rules={member ? [] : [{ required: true, message: s.login.emailRequired }, { type: "email", message: s.login.emailInvalid }]}
        >
          <Input disabled={Boolean(member)} inputMode="email" autoComplete="off" />
        </Form.Item>
        <Form.Item name="phone" label={t.phone} extra={t.phoneHint} rules={[{ validator: (_, v: string) => (phoneProblem(v) ? Promise.reject(new Error(t.phoneHint)) : Promise.resolve()) }]}>
          <Input inputMode="tel" autoComplete="off" />
        </Form.Item>
        <Typography.Text strong>{t.access}</Typography.Text>
        <Typography.Paragraph type="secondary" style={{ marginBottom: 8 }}>
          {t.accessHelp}
        </Typography.Paragraph>
        <Form.List name="access">
          {(fields, { add, remove }) => (
            <>
              {fields.map((field) => (
                <AccessRow key={field.key} name={field.name} onRemove={fields.length > 1 ? () => remove(field.name) : undefined} apps={me.apps.map((a) => ({ value: a.appId, label: appName(a.appId) }))} />
              ))}
              {fields.length < me.apps.length ? (
                <Button type="dashed" icon={<PlusOutlined />} onClick={() => add({})} block>
                  {t.addApp}
                </Button>
              ) : null}
            </>
          )}
        </Form.List>
      </Form>
      {error ? <Alert type="error" showIcon style={{ marginTop: 12 }} message={error} /> : null}
    </Modal>
  );
}

function AccessRow({ name, onRemove, apps }: { name: number; onRemove?: () => void; apps: { value: string; label: string }[] }) {
  const form = Form.useFormInstance();
  const role = Form.useWatch(["access", name, "role"], form) as string | undefined;
  return (
    <div style={{ marginBottom: 8 }}>
      <Space align="start" wrap style={{ width: "100%" }}>
        <Form.Item name={[name, "appId"]} style={{ marginBottom: 0, minWidth: 220 }}>
          <Select placeholder={s.requests.chooseApp} options={apps} aria-label={s.common.app} />
        </Form.Item>
        <Form.Item name={[name, "role"]} style={{ marginBottom: 0, minWidth: 160 }}>
          <Select placeholder={s.team.role} options={MEMBER_ROLES.map((r) => ({ value: r, label: label(s.roles, r) }))} aria-label={s.team.role} />
        </Form.Item>
        {onRemove ? <Button icon={<MinusCircleOutlined />} onClick={onRemove} aria-label={s.common.remove} /> : null}
      </Space>
      {role ? (
        <div className="muted" style={{ fontSize: 12, marginTop: 2 }}>
          {s.roleHelp[role]}
        </div>
      ) : null}
    </div>
  );
}
