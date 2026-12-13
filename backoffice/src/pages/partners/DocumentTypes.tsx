import { PlusOutlined } from "@ant-design/icons";
import { Button, Form, Input, Modal, Switch, Table, Typography } from "antd";
import { useState } from "react";
import { Link } from "react-router";
import { applyApiError, ErrorAlert, PageHeading, RoleGate, Time, useCan } from "../../components/common";
import { api } from "../../lib/client";
import { useApiQuery } from "../../lib/hooks";
import { cursorPage } from "../../lib/partners";
import type { DocumentType } from "../../lib/types";

interface Values {
  en: string;
  am?: string;
  description?: string;
  active: boolean;
}

/** The list staff pick from when they request a document from a partner. */
export function DocumentTypesPage() {
  const canWrite = useCan("write");
  const q = useApiQuery<unknown>(["document-types"], "document-types");
  const rows = cursorPage<DocumentType>(q.data).items;
  const [editing, setEditing] = useState<DocumentType | "new" | null>(null);
  const [error, setError] = useState<unknown>(null);

  const setActive = async (t: DocumentType, active: boolean) => {
    setError(null);
    try {
      await api(`document-types/${t.id}`, { method: "PATCH", body: { active } });
      await q.refetch();
    } catch (e) {
      setError(e);
    }
  };

  return (
    <div style={{ maxWidth: 1000 }}>
      <PageHeading
        title="Document types"
        subtitle="KYC documents staff can request from a partner. An inactive type cannot be requested any more; documents already requested keep it."
        extra={
          <span>
            <Link to="/partners" style={{ marginInlineEnd: 12 }}>
              Partners
            </Link>
            <RoleGate ability="write">
              <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing("new")}>
                Add document type
              </Button>
            </RoleGate>
          </span>
        }
      />
      <ErrorAlert error={q.error} title="Could not load the document types" />
      <ErrorAlert error={error} />
      <Table<DocumentType>
        size="small"
        rowKey="id"
        loading={q.isLoading}
        pagination={false}
        dataSource={rows}
        locale={{ emptyText: "No document types yet. Add the documents you usually ask for, like a trade licence or a TIN certificate." }}
        columns={[
          { title: "Name (English)", render: (_, t) => t.name?.en ?? "-" },
          { title: "Name (Amharic)", render: (_, t) => t.name?.am || <Typography.Text type="secondary">-</Typography.Text> },
          { title: "Description", render: (_, t) => <span style={{ whiteSpace: "pre-wrap" }}>{t.description || "-"}</span> },
          { title: "Active", render: (_, t) => <Switch aria-label={`Active: ${t.name?.en ?? t.id}`} checked={t.active} disabled={!canWrite} onChange={(v) => setActive(t, v)} /> },
          { title: "Changed", render: (_, t) => <Time value={t.updatedAt ?? t.createdAt ?? null} /> },
          {
            title: "",
            render: (_, t) => (
              <RoleGate ability="write">
                <Button size="small" onClick={() => setEditing(t)}>
                  Edit
                </Button>
              </RoleGate>
            ),
          },
        ]}
      />
      {editing && <TypeModal value={editing === "new" ? null : editing} onClose={() => setEditing(null)} onSaved={() => q.refetch()} />}
    </div>
  );
}

function TypeModal({ value, onClose, onSaved }: { value: DocumentType | null; onClose: () => void; onSaved: () => Promise<unknown> }) {
  const [form] = Form.useForm<Values>();
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const submit = async (v: Values) => {
    setBusy(true);
    setError(null);
    const name: Record<string, string> = { en: v.en.trim() };
    if (v.am?.trim()) name.am = v.am.trim();
    const body = { name, description: v.description?.trim() || null, active: !!v.active };
    try {
      if (value) await api(`document-types/${value.id}`, { method: "PATCH", body });
      else await api("document-types", { method: "POST", body });
      await onSaved();
      onClose();
    } catch (e) {
      setError(e);
      applyApiError(form, e, { "name.en": "en", "name.am": "am" });
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal open title={value ? "Edit document type" : "Add a document type"} onCancel={onClose} onOk={() => form.submit()} okText="Save" confirmLoading={busy} maskClosable={false}>
      <ErrorAlert error={error} />
      <Form
        form={form}
        layout="vertical"
        onFinish={submit}
        initialValues={value ? { en: value.name?.en ?? "", am: value.name?.am ?? "", description: value.description ?? "", active: value.active } : { active: true }}
      >
        <Form.Item label="Name (English)" name="en" rules={[{ required: true, message: "Enter a name" }, { max: 100 }]}>
          <Input placeholder="For example Trade licence" />
        </Form.Item>
        <Form.Item label="Name (Amharic, optional)" name="am" rules={[{ max: 100 }]}>
          <Input />
        </Form.Item>
        <Form.Item label="Description (optional)" name="description" extra="The partner sees this when the document is requested." rules={[{ max: 500 }]}>
          <Input.TextArea rows={3} showCount maxLength={500} />
        </Form.Item>
        <Form.Item label="Active (can be requested)" name="active" valuePropName="checked">
          <Switch />
        </Form.Item>
      </Form>
    </Modal>
  );
}
