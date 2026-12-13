import { Alert, App as AntApp, Button, Card, Col, Descriptions, Form, Input, Modal, Row, Select, Space, Typography } from "antd";
import { useState } from "react";
import { applyApiError, ConfirmButton, ErrorAlert, RoleGate, StatusTag, Time } from "../../../components/common";
import { api } from "../../../lib/client";
import { companyPatch, KYC_HELP, partnerName } from "../../../lib/partners";
import { KYC_STATUSES, type KycStatus, type PartnerCompany } from "../../../lib/types";
import { CompanyFields, OwnerFields } from "../PartnerCreate";
import type { PartnerTabProps } from "./types";

const REASON = { label: "Reason (staff only, written to the audit log)", minLength: 3, required: true, maxLength: 500 };

export function OverviewTab({ partner, reload }: PartnerTabProps) {
  return (
    <Row gutter={[12, 12]}>
      <Col xs={24} xl={12}>
        <CompanyCard partner={partner} reload={reload} />
      </Col>
      <Col xs={24} xl={12}>
        <Space direction="vertical" size={12} style={{ width: "100%" }}>
          <StatusCard partner={partner} reload={reload} />
          <KycCard partner={partner} reload={reload} />
          <OwnerCard partner={partner} reload={reload} />
        </Space>
      </Col>
    </Row>
  );
}

function CompanyCard({ partner: p, reload }: PartnerTabProps) {
  const [editing, setEditing] = useState(false);
  const c = p.company ?? ({} as PartnerCompany);
  const v = (x: string | null | undefined) => x || <Typography.Text type="secondary">-</Typography.Text>;
  return (
    <Card
      size="small"
      title="Company"
      extra={
        <RoleGate ability="write">
          <Button size="small" onClick={() => setEditing(true)}>
            Edit company
          </Button>
        </RoleGate>
      }
    >
      <Descriptions size="small" column={1} bordered>
        <Descriptions.Item label="Legal name">{v(c.legalName)}</Descriptions.Item>
        <Descriptions.Item label="Trade name">{v(c.tradeName)}</Descriptions.Item>
        <Descriptions.Item label="Country">{v(c.country)}</Descriptions.Item>
        <Descriptions.Item label="Registration number">{v(c.registrationNumber)}</Descriptions.Item>
        <Descriptions.Item label="Tax id (TIN)">{v(c.taxId)}</Descriptions.Item>
        <Descriptions.Item label="Address">
          <span style={{ whiteSpace: "pre-wrap" }}>{v(c.address)}</span>
        </Descriptions.Item>
        <Descriptions.Item label="Website">{c.website ? <a href={c.website} target="_blank" rel="noreferrer noopener">{c.website}</a> : v(null)}</Descriptions.Item>
        <Descriptions.Item label="Email">{v(c.email)}</Descriptions.Item>
        <Descriptions.Item label="Phone">{v(c.phone)}</Descriptions.Item>
        <Descriptions.Item label="Added">
          <Time value={p.createdAt} />
        </Descriptions.Item>
        <Descriptions.Item label="Changed">
          <Time value={p.updatedAt} />
        </Descriptions.Item>
      </Descriptions>
      {editing && <EditCompanyModal partner={p} reload={reload} onClose={() => setEditing(false)} />}
    </Card>
  );
}

function EditCompanyModal({ partner: p, reload, onClose }: PartnerTabProps & { onClose: () => void }) {
  const [form] = Form.useForm<PartnerCompany>();
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const submit = async (values: PartnerCompany) => {
    setBusy(true);
    setError(null);
    try {
      const body = companyPatch(values, p.company ?? {});
      if (Object.keys(body).length) await api(`partners/${p.id}`, { method: "PATCH", body });
      await reload();
      onClose();
    } catch (e) {
      setError(e);
      applyApiError(form, e);
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal open width={760} title={`Edit ${partnerName(p)}`} onCancel={onClose} onOk={() => form.submit()} okText="Save company" confirmLoading={busy} maskClosable={false}>
      <ErrorAlert error={error} />
      <Form form={form} layout="vertical" onFinish={submit} initialValues={p.company}>
        <CompanyFields />
      </Form>
    </Modal>
  );
}

function StatusCard({ partner: p, reload }: PartnerTabProps) {
  const act = async (action: "suspend" | "unsuspend", reason: string) => {
    await api(`partners/${p.id}/${action}`, { method: "POST", body: { reason } });
    await reload();
  };
  return (
    <Card size="small" title="Status">
      <Space wrap>
        <StatusTag value={p.status} />
        <Typography.Text>
          {p.status === "SUSPENDED" ? "Nobody from this company can sign in to the partner portal. Their apps keep running." : "The company's people can sign in to the partner portal."}
        </Typography.Text>
      </Space>
      {p.statusReason && (
        <div style={{ marginTop: 6 }}>
          <Typography.Text type="secondary">Reason: </Typography.Text>
          <span style={{ whiteSpace: "pre-wrap" }}>{p.statusReason}</span>
        </div>
      )}
      <RoleGate ability="write">
        <div style={{ marginTop: 8 }}>
          {p.status === "ACTIVE" ? (
            <ConfirmButton
              label="Suspend partner"
              danger
              title={`Suspend ${partnerName(p)}?`}
              okText="Suspend"
              description="Everyone from this company is signed out of the partner portal and cannot sign in until you unsuspend it. Their mini apps are not changed: pause or kill an app on its own page."
              reason={REASON}
              onConfirm={(reason) => act("suspend", reason)}
            />
          ) : (
            <ConfirmButton label="Unsuspend partner" type="primary" title={`Unsuspend ${partnerName(p)}?`} okText="Unsuspend" description="The company's people can sign in again." reason={REASON} onConfirm={(reason) => act("unsuspend", reason)} />
          )}
        </div>
      </RoleGate>
    </Card>
  );
}

function KycCard({ partner: p, reload }: PartnerTabProps) {
  const [open, setOpen] = useState(false);
  return (
    <Card
      size="small"
      title="KYC"
      extra={
        <RoleGate ability="write">
          <Button size="small" onClick={() => setOpen(true)}>
            Set KYC status
          </Button>
        </RoleGate>
      }
    >
      <Space wrap>
        <StatusTag value={p.kycStatus} />
        <Typography.Text>{KYC_HELP[p.kycStatus] ?? ""}</Typography.Text>
      </Space>
      {p.kycNote && (
        <div style={{ marginTop: 6 }}>
          <Typography.Text type="secondary">Note: </Typography.Text>
          <span style={{ whiteSpace: "pre-wrap" }}>{p.kycNote}</span>
        </div>
      )}
      <Typography.Paragraph type="secondary" style={{ margin: "6px 0 0", fontSize: 12 }}>
        Check the documents on the Documents tab first.
      </Typography.Paragraph>
      {open && <KycModal partner={p} reload={reload} onClose={() => setOpen(false)} />}
    </Card>
  );
}

function KycModal({ partner: p, reload, onClose }: PartnerTabProps & { onClose: () => void }) {
  const [status, setStatus] = useState<KycStatus>(p.kycStatus);
  const [note, setNote] = useState(p.kycNote ?? "");
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const noteNeeded = status === "REJECTED" && note.trim().length < 3;
  const save = async () => {
    setBusy(true);
    setError(null);
    try {
      await api(`partners/${p.id}/kyc`, { method: "PUT", body: { status, note: note.trim() } });
      await reload();
      onClose();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal open title="Set KYC status" onCancel={onClose} onOk={save} okText="Save KYC status" okButtonProps={{ loading: busy, disabled: noteNeeded }} maskClosable={false}>
      <ErrorAlert error={error} />
      <div style={{ marginBottom: 4 }}>Status</div>
      <Select aria-label="KYC status" style={{ width: "100%" }} value={status} onChange={setStatus} options={KYC_STATUSES.map((s) => ({ value: s, label: s }))} />
      <Typography.Paragraph type="secondary" style={{ marginTop: 6 }}>
        {KYC_HELP[status]}
      </Typography.Paragraph>
      <div style={{ marginBottom: 4 }}>Note{status === "REJECTED" ? " (required: the partner reads why)" : " (optional)"}</div>
      <Input.TextArea aria-label="KYC note" rows={3} value={note} onChange={(e) => setNote(e.target.value)} maxLength={500} showCount />
    </Modal>
  );
}

function OwnerCard({ partner: p, reload }: PartnerTabProps) {
  const { message } = AntApp.useApp();
  const [replacing, setReplacing] = useState(false);
  const o = p.owner;
  return (
    <Card
      size="small"
      title="Owner"
      extra={
        <RoleGate ability="write">
          <Space>
            {o && (
              <ConfirmButton
                label="Resend invite"
                title={`Send the invitation again to ${o.email}?`}
                okText="Resend"
                description="They get a new email with the link to the partner portal."
                onConfirm={async () => {
                  await api(`partners/${p.id}/owner/resend-invite`, { method: "POST" });
                  message.success("Invitation sent");
                  await reload();
                }}
              />
            )}
            <Button size="small" danger={!!o} onClick={() => setReplacing(true)}>
              {o ? "Replace owner" : "Add owner"}
            </Button>
          </Space>
        </RoleGate>
      }
    >
      {o ? (
        <Descriptions size="small" column={1}>
          <Descriptions.Item label="Name">{o.name}</Descriptions.Item>
          <Descriptions.Item label="Title">{o.title || "-"}</Descriptions.Item>
          <Descriptions.Item label="Email">{o.email}</Descriptions.Item>
          <Descriptions.Item label="Phone">{o.phone || "-"}</Descriptions.Item>
          <Descriptions.Item label="Invited">
            <Time value={o.invitedAt} />
          </Descriptions.Item>
          <Descriptions.Item label="Last sign-in">{o.lastSignInAt ? <Time value={o.lastSignInAt} /> : <Typography.Text type="secondary">never signed in yet</Typography.Text>}</Descriptions.Item>
        </Descriptions>
      ) : (
        <Alert type="warning" showIcon message="This partner has no owner." />
      )}
      {replacing && <ReplaceOwnerModal partner={p} reload={reload} onClose={() => setReplacing(false)} />}
    </Card>
  );
}

interface OwnerValues {
  name: string;
  email: string;
  phone?: string;
  title?: string;
}

function ReplaceOwnerModal({ partner: p, reload, onClose }: PartnerTabProps & { onClose: () => void }) {
  const [form] = Form.useForm<OwnerValues>();
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const submit = async (v: OwnerValues) => {
    setBusy(true);
    setError(null);
    try {
      const body: Record<string, string> = { name: v.name.trim(), email: v.email.trim().toLowerCase() };
      if (v.phone?.trim()) body.phone = v.phone.trim();
      if (v.title?.trim()) body.title = v.title.trim();
      await api(`partners/${p.id}/owner`, { method: "POST", body });
      await reload();
      onClose();
    } catch (e) {
      setError(e);
      applyApiError(form, e);
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal open width={680} title={p.owner ? "Replace the owner" : "Add an owner"} onCancel={onClose} onOk={() => form.submit()} okText={p.owner ? "Replace owner" : "Add owner"} okButtonProps={{ danger: !!p.owner }} confirmLoading={busy} maskClosable={false}>
      {p.owner && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message={`${p.owner.name} (${p.owner.email}) stops being the owner and is signed out of the portal. The new owner gets an invitation and controls the team, payout accounts and documents.`}
        />
      )}
      <ErrorAlert error={error} />
      <Form form={form} layout="vertical" onFinish={submit}>
        <OwnerFields names={{ name: "name", email: "email", phone: "phone", title: "title" }} />
      </Form>
    </Modal>
  );
}
