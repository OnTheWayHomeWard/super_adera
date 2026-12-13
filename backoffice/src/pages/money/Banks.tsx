import { PlusOutlined } from "@ant-design/icons";
import { Button, Form, Input, Modal, Switch, Table, Typography } from "antd";
import { useState } from "react";
import { applyApiError, ErrorAlert, Mono, PageHeading, RoleGate, useCan } from "../../components/common";
import { api } from "../../lib/client";
import { useApiQuery } from "../../lib/hooks";
import { accountNumberMatches, patternProblem } from "../../lib/money";
import { cursorPage } from "../../lib/partners";
import type { Bank } from "../../lib/types";

interface Values {
  code: string;
  en: string;
  am?: string;
  accountNumberPattern?: string;
  accountNumberHint?: string;
  visible: boolean;
  sample?: string;
}

/** Banks partners can pick for an ETB payout account. Only visible banks are offered. */
export function BanksPage() {
  const canWrite = useCan("write");
  const q = useApiQuery<unknown>(["banks"], "banks");
  const rows = cursorPage<Bank>(q.data).items;
  const [editing, setEditing] = useState<Bank | "new" | null>(null);
  const [error, setError] = useState<unknown>(null);
  const setVisible = async (b: Bank, visible: boolean) => {
    setError(null);
    try {
      await api(`banks/${b.id}`, { method: "PATCH", body: { visible } });
      await q.refetch();
    } catch (e) {
      setError(e);
    }
  };
  return (
    <div style={{ maxWidth: 1100 }}>
      <PageHeading
        title="Banks"
        subtitle="Banks partners can choose for ETB payouts. Hiding a bank stops new accounts with it; existing accounts keep working."
        extra={
          <RoleGate ability="write">
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing("new")}>
              Add bank
            </Button>
          </RoleGate>
        }
      />
      <ErrorAlert error={q.error} title="Could not load the banks" />
      <ErrorAlert error={error} />
      <Table<Bank>
        size="small"
        rowKey="id"
        loading={q.isLoading}
        pagination={false}
        dataSource={rows}
        scroll={{ x: "max-content" }}
        locale={{ emptyText: "No banks yet. Partners cannot add an ETB payout account until there is a visible bank." }}
        columns={[
          { title: "Code", render: (_, b) => <Mono>{b.code}</Mono> },
          { title: "Name (English)", render: (_, b) => b.name?.en ?? "-" },
          { title: "Name (Amharic)", render: (_, b) => b.name?.am || <Typography.Text type="secondary">-</Typography.Text> },
          { title: "Account number rule", render: (_, b) => (b.accountNumberPattern ? <Mono>{b.accountNumberPattern}</Mono> : <Typography.Text type="secondary">any</Typography.Text>) },
          { title: "Hint for partners", render: (_, b) => b.accountNumberHint || "-" },
          { title: "Visible", render: (_, b) => <Switch aria-label={`Visible: ${b.code}`} checked={b.visible} disabled={!canWrite} onChange={(v) => setVisible(b, v)} /> },
          {
            title: "",
            render: (_, b) => (
              <RoleGate ability="write">
                <Button size="small" onClick={() => setEditing(b)}>
                  Edit
                </Button>
              </RoleGate>
            ),
          },
        ]}
      />
      {editing && <BankModal value={editing === "new" ? null : editing} onClose={() => setEditing(null)} onSaved={() => q.refetch()} />}
    </div>
  );
}

function BankModal({ value, onClose, onSaved }: { value: Bank | null; onClose: () => void; onSaved: () => Promise<unknown> }) {
  const [form] = Form.useForm<Values>();
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const pattern = Form.useWatch("accountNumberPattern", form);
  const sample = Form.useWatch("sample", form);
  const submit = async (v: Values) => {
    setBusy(true);
    setError(null);
    const name: Record<string, string> = { en: v.en.trim() };
    if (v.am?.trim()) name.am = v.am.trim();
    const body = {
      code: v.code.trim().toUpperCase(),
      name,
      accountNumberPattern: v.accountNumberPattern?.trim() ?? "",
      accountNumberHint: v.accountNumberHint?.trim() || null,
      visible: !!v.visible,
    };
    try {
      if (value) await api(`banks/${value.id}`, { method: "PATCH", body });
      else await api("banks", { method: "POST", body });
      await onSaved();
      onClose();
    } catch (e) {
      setError(e);
      applyApiError(form, e, { "name.en": "en", "name.am": "am" });
    } finally {
      setBusy(false);
    }
  };
  const sampleOk = sample?.trim() ? accountNumberMatches(pattern, sample) : null;
  return (
    <Modal open width={640} title={value ? `Edit ${value.code}` : "Add a bank"} onCancel={onClose} onOk={() => form.submit()} okText="Save bank" confirmLoading={busy} maskClosable={false}>
      <ErrorAlert error={error} />
      <Form
        form={form}
        layout="vertical"
        onFinish={submit}
        initialValues={
          value
            ? { code: value.code, en: value.name?.en ?? "", am: value.name?.am ?? "", accountNumberPattern: value.accountNumberPattern ?? "", accountNumberHint: value.accountNumberHint ?? "", visible: value.visible }
            : { visible: true }
        }
      >
        <Form.Item label="Code" name="code" extra="Short and unique, for example CBE." rules={[{ required: true, message: "Enter a code" }, { pattern: /^[A-Za-z0-9_]{2,30}$/, message: "2 to 30 letters, digits or _" }]}>
          <Input style={{ width: 200 }} />
        </Form.Item>
        <Form.Item label="Name (English)" name="en" rules={[{ required: true, message: "Enter the name" }, { max: 100 }]}>
          <Input placeholder="Commercial Bank of Ethiopia" />
        </Form.Item>
        <Form.Item label="Name (Amharic)" name="am" rules={[{ max: 100 }]}>
          <Input />
        </Form.Item>
        <Form.Item
          label="Account number rule (regular expression)"
          name="accountNumberPattern"
          extra="The whole account number must match it. For example ^1000\d{9}$ for 13 digits starting with 1000."
          rules={[{ required: true, message: "Enter the rule" }, { validator: async (_, v) => { const p = patternProblem(v); if (p) throw new Error(p); } }]}
        >
          <Input style={{ fontFamily: "monospace" }} />
        </Form.Item>
        <Form.Item label="Try an account number" name="sample" validateStatus={sampleOk === false ? "warning" : undefined} help={sampleOk === null ? "Not saved; only to check the rule." : sampleOk ? "Matches the rule." : "Does not match the rule."}>
          <Input style={{ width: 260 }} />
        </Form.Item>
        <Form.Item label="Hint for partners" name="accountNumberHint" extra="Shown under the account number field, for example: 13 digits, starts with 1000." rules={[{ max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item label="Visible to partners" name="visible" valuePropName="checked">
          <Switch />
        </Form.Item>
      </Form>
    </Modal>
  );
}
