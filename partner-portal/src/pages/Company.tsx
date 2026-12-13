import { DownloadOutlined, UploadOutlined } from "@ant-design/icons";
import { Alert, App, Button, Card, Col, Descriptions, Empty, Form, Input, List, Modal, Row, Space, Table, Upload } from "antd";
import type { UploadFile } from "antd";
import { useState } from "react";
import { useMe } from "../auth/MeContext";
import { ErrorBox, Loadable, PageHeader, StatusTag } from "../components/common";
import { s } from "../i18n";
import { isOwner, isSuspended } from "../lib/abilities";
import { api } from "../lib/client";
import { normalizeDocuments, openSlots, slotName, slotNote } from "../lib/documents";
import { openDocument } from "../lib/download";
import { ApiError, describeError } from "../lib/errors";
import { ACCEPT_ATTR, sizeText, uploadProblem } from "../lib/files";
import { formatDate, formatTime, i18nText } from "../lib/format";
import { useApiMutation, useApiQuery } from "../lib/hooks";
import type { Company, DocumentSlot, KycStatus, PartnerDocument } from "../lib/types";
import { useQueryClient } from "@tanstack/react-query";

interface CompanyAnswer {
  company?: Company;
  kycStatus?: KycStatus;
  kycNote?: string | null;
}

/** GET /company: {company, kycStatus, kycNote} or the company fields themselves. */
export function companyOf(raw: CompanyAnswer & Company): { company: Company; kycStatus?: KycStatus; kycNote?: string | null } {
  if (raw.company) return { company: raw.company, kycStatus: raw.kycStatus, kycNote: raw.kycNote };
  return { company: raw, kycStatus: raw.kycStatus, kycNote: raw.kycNote };
}

const CONTACT_FIELDS = ["email", "phone", "address", "website"] as const;

export function CompanyPage() {
  const { me, refresh } = useMe();
  const q = useApiQuery<CompanyAnswer & Company>(["company"], "company");
  const [editing, setEditing] = useState(false);
  const owner = isOwner(me) && !isSuspended(me);
  const c = s.company;
  return (
    <>
      <PageHeader title={c.title} />
      <Row gutter={[16, 16]}>
        <Col xs={24} xl={12}>
          <Card
            title={c.details}
            extra={
              owner ? (
                <Button size="small" onClick={() => setEditing(true)}>
                  {c.editContact}
                </Button>
              ) : null
            }
          >
            <Loadable q={q}>
              {(raw) => {
                const { company } = companyOf(raw);
                return (
                  <>
                    <Descriptions column={1} size="small">
                      <Descriptions.Item label={c.legalName}>{company.legalName || "-"}</Descriptions.Item>
                      <Descriptions.Item label={c.tradeName}>{company.tradeName || "-"}</Descriptions.Item>
                      <Descriptions.Item label={c.country}>{company.country || "-"}</Descriptions.Item>
                      <Descriptions.Item label={c.registrationNumber}>{company.registrationNumber || "-"}</Descriptions.Item>
                      <Descriptions.Item label={c.taxId}>{company.taxId || "-"}</Descriptions.Item>
                      <Descriptions.Item label={c.address}>{company.address || "-"}</Descriptions.Item>
                      <Descriptions.Item label={c.website}>{company.website || "-"}</Descriptions.Item>
                      <Descriptions.Item label={c.email}>{company.email || "-"}</Descriptions.Item>
                      <Descriptions.Item label={c.phone}>{company.phone || "-"}</Descriptions.Item>
                    </Descriptions>
                    <p className="muted" style={{ marginTop: 8, marginBottom: 0 }}>
                      {c.readOnlyNote}
                    </p>
                    {editing ? (
                      <ContactModal
                        company={company}
                        onClose={() => setEditing(false)}
                        onSaved={() => {
                          setEditing(false);
                          void refresh();
                        }}
                      />
                    ) : null}
                  </>
                );
              }}
            </Loadable>
          </Card>
        </Col>
        <Col xs={24} xl={12}>
          <Card title={c.kyc}>
            {(() => {
              const fromCompany = q.data ? companyOf(q.data) : null;
              const status = fromCompany?.kycStatus ?? me.partner.kycStatus;
              const note = fromCompany?.kycNote ?? me.partner.kycNote;
              return (
                <>
                  <StatusTag status={status} />
                  <span style={{ marginLeft: 8 }}>{status === "VERIFIED" ? s.home.kycVerified : status === "REJECTED" ? s.home.kycRejected : s.home.kycPending}</span>
                  {note ? (
                    <p style={{ marginTop: 8 }}>
                      <strong>{c.kycNote}:</strong> {note}
                    </p>
                  ) : null}
                </>
              );
            })()}
          </Card>
        </Col>
        <Col span={24}>
          <Documents />
        </Col>
      </Row>
    </>
  );
}

function ContactModal({ company, onClose, onSaved }: { company: Company; onClose: () => void; onSaved: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<Record<(typeof CONTACT_FIELDS)[number], string>>();
  const [error, setError] = useState<string | null>(null);
  const save = useApiMutation<unknown, Record<string, string | null>>((body) => ({ path: "company", method: "PATCH", body }), [["company"]]);
  const c = s.company;
  const submit = async (v: Record<string, string>) => {
    setError(null);
    const body: Record<string, string | null> = {};
    for (const k of CONTACT_FIELDS) body[k] = (v[k] ?? "").trim() || null;
    try {
      await save.mutateAsync(body);
      message.success(s.common.saved);
      onSaved();
    } catch (e) {
      if (e instanceof ApiError) form.setFields(Object.entries(e.fields).filter(([k]) => (CONTACT_FIELDS as readonly string[]).includes(k)).map(([name, msg]) => ({ name: name as "email", errors: [msg] })));
      setError(describeError(e));
    }
  };
  return (
    <Modal open title={c.editContact} onCancel={onClose} onOk={() => form.submit()} okText={s.common.save} confirmLoading={save.isPending} destroyOnHidden>
      <Form
        form={form}
        layout="vertical"
        requiredMark={false}
        onFinish={submit}
        initialValues={{ email: company.email ?? "", phone: company.phone ?? "", address: company.address ?? "", website: company.website ?? "" }}
      >
        <Form.Item name="email" label={c.email} rules={[{ type: "email", message: s.login.emailInvalid }]}>
          <Input inputMode="email" />
        </Form.Item>
        <Form.Item name="phone" label={c.phone} extra={s.team.phoneHint}>
          <Input inputMode="tel" />
        </Form.Item>
        <Form.Item name="address" label={c.address}>
          <Input.TextArea rows={2} maxLength={300} />
        </Form.Item>
        <Form.Item name="website" label={c.website} rules={[{ type: "url", message: s.requests.validation.https }]}>
          <Input placeholder="https://" />
        </Form.Item>
      </Form>
      {error ? <Alert type="error" showIcon message={error} /> : null}
    </Modal>
  );
}

function Documents() {
  const { me } = useMe();
  const { message } = App.useApp();
  const q = useApiQuery<unknown>(["documents"], "documents");
  const [uploading, setUploading] = useState<{ slot: DocumentSlot | null } | null>(null);
  const owner = isOwner(me) && !isSuspended(me);
  const c = s.company;
  if (q.isError) return <Card title={c.documents}><ErrorBox error={q.error} retry={() => q.refetch()} compact /></Card>;
  const docs = normalizeDocuments(q.data);
  const open = openSlots(docs);
  const download = (d: PartnerDocument) => openDocument(`documents/${d.id}/download`, d.fileName || d.title || "document").catch((e) => message.error(describeError(e)));
  return (
    <Space direction="vertical" size="large" style={{ width: "100%" }}>
      {!owner ? <Alert type="info" message={c.ownerOnly} /> : null}
      <Card
        title={c.requested}
        loading={q.isPending}
        extra={
          owner ? (
            <Button icon={<UploadOutlined />} onClick={() => setUploading({ slot: null })}>
              {c.upload}
            </Button>
          ) : null
        }
      >
        {open.length === 0 ? (
          <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={c.noRequested} />
        ) : (
          <>
            <p className="muted">{c.requestedIntro}</p>
            <List
              dataSource={open}
              renderItem={(slot) => (
                <List.Item
                  actions={
                    owner
                      ? [
                          <Button key="up" type="primary" icon={<UploadOutlined />} onClick={() => setUploading({ slot })}>
                            {c.upload}
                          </Button>,
                        ]
                      : []
                  }
                >
                  <List.Item.Meta title={slotName(slot)} description={[slotNote(slot) && slotNote(slot) !== slotName(slot) ? slotNote(slot) : null, slot.requestedAt ? formatDate(slot.requestedAt) : null].filter(Boolean).join(" · ") || undefined} />
                </List.Item>
              )}
            />
          </>
        )}
      </Card>
      <Card title={c.uploaded} loading={q.isPending}>
        <Table<PartnerDocument>
          rowKey="id"
          dataSource={docs.uploaded}
          pagination={false}
          scroll={{ x: true }}
          locale={{ emptyText: c.noUploaded }}
          columns={[
            { title: c.docTitle, dataIndex: "title" },
            { title: c.type, render: (_, d) => i18nText(d.documentType?.name ?? "") || "-", responsive: ["md"] },
            { title: c.uploadedAt, render: (_, d) => formatTime(d.uploadedAt ?? d.createdAt) },
            { title: s.common.status, render: (_, d) => <StatusTag status={d.status} /> },
            { title: c.reviewNote, dataIndex: "reviewNote", render: (v: string | null) => v || "-", responsive: ["lg"] },
            { title: "", render: (_, d) => <span className="muted">{sizeText(d.sizeBytes ?? d.size)}</span>, responsive: ["lg"] },
            {
              title: "",
              render: (_, d) => (
                <Space wrap>
                  {d.hasFile === false ? null : (
                    <Button size="small" icon={<DownloadOutlined />} onClick={() => download(d)}>
                      {s.common.download}
                    </Button>
                  )}
                  {owner && d.status === "REJECTED" ? (
                    <Button size="small" icon={<UploadOutlined />} onClick={() => setUploading({ slot: d })}>
                      {c.uploadAgain}
                    </Button>
                  ) : null}
                </Space>
              ),
            },
          ]}
        />
      </Card>
      {uploading ? <UploadModal slot={uploading.slot} onClose={() => setUploading(null)} /> : null}
    </Space>
  );
}

function UploadModal({ slot, onClose }: { slot: DocumentSlot | null; onClose: () => void }) {
  const { message } = App.useApp();
  const client = useQueryClient();
  const [form] = Form.useForm<{ title: string }>();
  const [files, setFiles] = useState<UploadFile[]>([]);
  const [fileError, setFileError] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const c = s.company;

  const submit = async (v: { title: string }) => {
    const file = files[0]?.originFileObj as File | undefined;
    const problem = uploadProblem(file ?? null);
    setFileError(problem);
    if (problem || !file) return;
    setBusy(true);
    setError(null);
    try {
      const fd = new FormData();
      fd.set("file", file);
      fd.set("title", v.title.trim());
      if (slot) fd.set("requestId", slot.id);
      await api("documents", { method: "POST", form: fd });
      await client.invalidateQueries({ queryKey: ["p", "documents"] });
      message.success(c.uploadedMsg);
      onClose();
    } catch (e) {
      setError(describeError(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal open title={slot ? `${c.uploadTitle}: ${slotName(slot)}` : c.uploadTitle} onCancel={onClose} onOk={() => form.submit()} okText={c.upload} confirmLoading={busy} destroyOnHidden>
      <Form form={form} layout="vertical" requiredMark={false} onFinish={submit} initialValues={{ title: slot ? slotName(slot) : "" }}>
        <Form.Item name="title" label={c.docTitle} extra={c.docTitleHint} rules={[{ required: true, whitespace: true, message: s.requests.validation.required }, { max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item label={c.file} extra={c.fileHint} validateStatus={fileError ? "error" : undefined} help={fileError ?? undefined}>
          <Upload
            accept={ACCEPT_ATTR}
            maxCount={1}
            fileList={files}
            beforeUpload={(file) => {
              setFileError(uploadProblem(file));
              setFiles([{ uid: file.uid, name: file.name, size: file.size, type: file.type, originFileObj: file, status: "done" }]);
              return false;
            }}
            onRemove={() => {
              setFiles([]);
              return true;
            }}
          >
            <Button icon={<UploadOutlined />}>{c.chooseFile}</Button>
          </Upload>
        </Form.Item>
      </Form>
      {error ? <Alert type="error" showIcon message={error} /> : null}
    </Modal>
  );
}
