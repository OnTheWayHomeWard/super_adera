import { UploadOutlined } from "@ant-design/icons";
import { Button, Form, Input, Modal, Select, Space, Table, Typography, Upload } from "antd";
import type { UploadFile } from "antd";
import { useState } from "react";
import { Link } from "react-router";
import { applyApiError, ConfirmButton, ErrorAlert, RoleGate, StatusTag, Time } from "../../../components/common";
import { api, apiDownload } from "../../../lib/client";
import { i18nText } from "../../../lib/format";
import { useApiQuery } from "../../../lib/hooks";
import { cursorPage, documentFileProblem } from "../../../lib/partners";
import type { DocumentType, PartnerDocument } from "../../../lib/types";
import type { PartnerTabProps } from "./types";

const REJECT = { label: "Why (the partner reads this)", minLength: 3, required: true, maxLength: 500 };
const APPROVE = { label: "Note (optional)", minLength: 3, required: false, maxLength: 500 };

function uploaderText(by: PartnerDocument["uploadedBy"]): string {
  const kind = typeof by === "string" ? by : by?.kind;
  const name = typeof by === "object" && by ? by.name : null;
  const who = kind === "STAFF" ? "staff" : kind === "PARTNER" ? "the partner" : "?";
  return name ? `${who} (${name})` : who;
}

function sizeText(bytes: number | null | undefined): string {
  if (!bytes) return "";
  return bytes >= 1024 * 1024 ? `${(bytes / 1024 / 1024).toFixed(1)} MB` : `${Math.max(1, Math.round(bytes / 1024))} KB`;
}

export function DocumentsTab({ partner: p, reload }: PartnerTabProps) {
  const docs = useApiQuery<unknown>(["partner-documents", p.id], `partners/${p.id}/documents`);
  const types = useApiQuery<unknown>(["document-types"], "document-types");
  const typeList = cursorPage<DocumentType>(types.data).items;
  const typeName = (d: PartnerDocument) => (d.documentType ? i18nText(d.documentType.name) : i18nText(typeList.find((t) => t.id === d.documentTypeId)?.name)) || null;
  const rows = cursorPage<PartnerDocument>(docs.data).items;
  const [uploading, setUploading] = useState(false);
  const [requesting, setRequesting] = useState(false);
  const [downloadError, setDownloadError] = useState<unknown>(null);
  const refresh = async () => {
    await docs.refetch();
    await reload();
  };
  const review = async (d: PartnerDocument, status: "APPROVED" | "REJECTED", note: string) => {
    await api(`partners/${p.id}/documents/${d.id}/review`, { method: "POST", body: { status, note } });
    await refresh();
  };

  return (
    <div>
      <Typography.Paragraph type="secondary">
        KYC documents. Upload a file you received yourself, or request a document: the owner sees the request in the partner portal and uploads the file there. Then approve or reject it,
        and set the KYC status on the Overview tab.
      </Typography.Paragraph>
      <RoleGate ability="write">
        <Space style={{ marginBottom: 12 }} wrap>
          <Button icon={<UploadOutlined />} onClick={() => setUploading(true)}>
            Upload a document
          </Button>
          <Button onClick={() => setRequesting(true)}>Request a document</Button>
          <Link to="/partners/document-types">Document types</Link>
        </Space>
      </RoleGate>
      <ErrorAlert error={docs.error} title="Could not load the documents" />
      <ErrorAlert error={downloadError} title="Could not download" />
      <Table<PartnerDocument>
        size="small"
        rowKey="id"
        loading={docs.isLoading}
        pagination={false}
        dataSource={rows}
        scroll={{ x: "max-content" }}
        locale={{ emptyText: "No documents yet." }}
        columns={[
          {
            title: "Document",
            render: (_, d) => (
              <div>
                <div>{d.title || typeName(d) || <Typography.Text type="secondary">(untitled)</Typography.Text>}</div>
                {d.title && typeName(d) && (
                  <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                    {typeName(d)}
                  </Typography.Text>
                )}
              </div>
            ),
          },
          { title: "Status", render: (_, d) => <StatusTag value={d.status} /> },
          {
            title: "Notes",
            render: (_, d) => (
              <div style={{ maxWidth: 320, whiteSpace: "pre-wrap" }}>
                {(d.requestNote ?? d.note) && <div>Asked: {d.requestNote ?? d.note}</div>}
                {d.reviewNote && <div>Review: {d.reviewNote}</div>}
                {!(d.requestNote ?? d.note) && !d.reviewNote && <Typography.Text type="secondary">-</Typography.Text>}
              </div>
            ),
          },
          {
            title: "File",
            render: (_, d) =>
              d.status === "REQUESTED" ? (
                <Typography.Text type="secondary">waiting for the partner</Typography.Text>
              ) : (
                <Space direction="vertical" size={0}>
                  <span>
                    {d.fileName ?? "file"} {sizeText(d.sizeBytes)}
                  </span>
                  <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                    by {uploaderText(d.uploadedBy)}
                  </Typography.Text>
                </Space>
              ),
          },
          { title: "Requested", render: (_, d) => <Time value={d.requestedAt ?? null} /> },
          { title: "Uploaded", render: (_, d) => <Time value={d.uploadedAt ?? null} /> },
          { title: "Reviewed", render: (_, d) => <Time value={d.reviewedAt ?? null} /> },
          {
            title: "",
            render: (_, d) => (
              <Space size={4} wrap>
                {d.status !== "REQUESTED" && (
                  <Button
                    size="small"
                    onClick={async () => {
                      setDownloadError(null);
                      try {
                        await apiDownload(`partners/${p.id}/documents/${d.id}/download`, d.fileName ?? "document");
                      } catch (e) {
                        setDownloadError(e);
                      }
                    }}
                  >
                    Download
                  </Button>
                )}
                {d.status !== "REQUESTED" && (
                  <RoleGate ability="write">
                    {d.status !== "APPROVED" && <ConfirmButton label="Approve" type="primary" title="Approve this document?" reason={APPROVE} onConfirm={(note) => review(d, "APPROVED", note)} />}
                    {d.status !== "REJECTED" && (
                      <ConfirmButton label="Reject" danger title="Reject this document?" description="The partner sees your note and can upload a new file." reason={REJECT} onConfirm={(note) => review(d, "REJECTED", note)} />
                    )}
                  </RoleGate>
                )}
              </Space>
            ),
          },
        ]}
      />
      {uploading && <UploadModal partnerId={p.id} types={typeList.filter((t) => t.active)} onClose={() => setUploading(false)} onDone={refresh} />}
      {requesting && <RequestModal partnerId={p.id} types={typeList.filter((t) => t.active)} onClose={() => setRequesting(false)} onDone={refresh} />}
    </div>
  );
}

function UploadModal({ partnerId, types, onClose, onDone }: { partnerId: string; types: DocumentType[]; onClose: () => void; onDone: () => Promise<unknown> }) {
  const [form] = Form.useForm<{ title: string; documentTypeId?: string }>();
  const [file, setFile] = useState<UploadFile | null>(null);
  const [fileError, setFileError] = useState<string | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const submit = async (v: { title: string; documentTypeId?: string }) => {
    const raw = file?.originFileObj as File | undefined;
    if (!raw) {
      setFileError("Choose a file.");
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const data = new FormData();
      data.append("file", raw);
      data.append("title", v.title.trim());
      if (v.documentTypeId) data.append("documentTypeId", v.documentTypeId);
      await api(`partners/${partnerId}/documents`, { method: "POST", form: data });
      await onDone();
      onClose();
    } catch (e) {
      setError(e);
      applyApiError(form, e);
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal open title="Upload a document" onCancel={onClose} onOk={() => form.submit()} okText="Upload" confirmLoading={busy} maskClosable={false}>
      <ErrorAlert error={error} />
      <Form form={form} layout="vertical" onFinish={submit}>
        <Form.Item label="File" required validateStatus={fileError ? "error" : undefined} help={fileError ?? "PDF, PNG or JPG, at most 10 MB. Only staff and the partner can open it."}>
          <Upload
            maxCount={1}
            accept=".pdf,.png,.jpg,.jpeg,application/pdf,image/png,image/jpeg"
            fileList={file ? [file] : []}
            beforeUpload={(f) => {
              const problem = documentFileProblem(f);
              setFileError(problem);
              setFile(problem ? null : { uid: f.uid, name: f.name, size: f.size, type: f.type, originFileObj: f });
              if (!problem && !form.getFieldValue("title")) form.setFieldValue("title", f.name.replace(/\.[^.]+$/, ""));
              return false;
            }}
            onRemove={() => setFile(null)}
          >
            <Button icon={<UploadOutlined />}>Choose file</Button>
          </Upload>
        </Form.Item>
        <Form.Item label="Title" name="title" rules={[{ required: true, message: "Give the document a title" }, { max: 200 }]}>
          <Input placeholder="For example Trade licence 2026" />
        </Form.Item>
        <Form.Item label="Type (optional)" name="documentTypeId">
          <Select allowClear placeholder="No type" options={types.map((t) => ({ value: t.id, label: i18nText(t.name) }))} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function RequestModal({ partnerId, types, onClose, onDone }: { partnerId: string; types: DocumentType[]; onClose: () => void; onDone: () => Promise<unknown> }) {
  const [form] = Form.useForm<{ documentTypeId: string; note?: string }>();
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const chosen = Form.useWatch("documentTypeId", form);
  const description = types.find((t) => t.id === chosen)?.description;
  const submit = async (v: { documentTypeId: string; note?: string }) => {
    setBusy(true);
    setError(null);
    try {
      await api(`partners/${partnerId}/documents/requests`, { method: "POST", body: { documentTypeId: v.documentTypeId, note: v.note?.trim() || null } });
      await onDone();
      onClose();
    } catch (e) {
      setError(e);
      applyApiError(form, e);
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal open title="Request a document" onCancel={onClose} onOk={() => form.submit()} okText="Request" confirmLoading={busy} maskClosable={false}>
      <Typography.Paragraph type="secondary">The owner sees the request in the partner portal and uploads the file there.</Typography.Paragraph>
      <ErrorAlert error={error} />
      {types.length === 0 && (
        <Typography.Paragraph type="warning">
          There are no active document types. <Link to="/partners/document-types">Add one first</Link>.
        </Typography.Paragraph>
      )}
      <Form form={form} layout="vertical" onFinish={submit}>
        <Form.Item label="Document" name="documentTypeId" rules={[{ required: true, message: "Choose the document type" }]} extra={description || undefined}>
          <Select aria-label="Document type" showSearch optionFilterProp="label" options={types.map((t) => ({ value: t.id, label: i18nText(t.name) }))} />
        </Form.Item>
        <Form.Item label="Note to the partner (optional)" name="note" rules={[{ max: 500 }]}>
          <Input.TextArea rows={3} showCount maxLength={500} placeholder="For example: a clear scan of both sides" />
        </Form.Item>
      </Form>
    </Modal>
  );
}
