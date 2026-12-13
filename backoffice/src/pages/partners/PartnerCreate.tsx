import { Alert, Button, Card, Col, Form, Input, Row, Space, Typography } from "antd";
import { useState } from "react";
import { Link, useNavigate } from "react-router";
import { applyApiError, ErrorAlert, PageHeading, useCan } from "../../components/common";
import { api } from "../../lib/client";
import { NEW_PARTNER_FIELD_MAP, newPartnerBody, type NewPartnerValues } from "../../lib/partners";
import type { Partner } from "../../lib/types";

/** Company fields, shared by "New partner" and "Edit company". */
export function CompanyFields() {
  return (
    <>
      <Form.Item label="Legal name" name="legalName" rules={[{ required: true, message: "Enter the registered company name" }, { max: 200 }]}>
        <Input />
      </Form.Item>
      <Form.Item label="Trade name" name="tradeName" extra="The name people know it by, if different." rules={[{ max: 200 }]}>
        <Input />
      </Form.Item>
      <Row gutter={12}>
        <Col xs={24} sm={8}>
          <Form.Item
            label="Country"
            name="country"
            extra="Two letters, for example ET."
            normalize={(v: string) => (v ?? "").toUpperCase()}
            rules={[{ required: true, message: "Enter the country" }, { pattern: /^[A-Za-z]{2}$/, message: "Two letters (ISO code), for example ET" }]}
          >
            <Input maxLength={2} />
          </Form.Item>
        </Col>
        <Col xs={24} sm={8}>
          <Form.Item label="Registration number" name="registrationNumber" rules={[{ max: 100 }]}>
            <Input />
          </Form.Item>
        </Col>
        <Col xs={24} sm={8}>
          <Form.Item label="Tax id (TIN)" name="taxId" rules={[{ max: 100 }]}>
            <Input />
          </Form.Item>
        </Col>
      </Row>
      <Form.Item label="Address" name="address" rules={[{ max: 500 }]}>
        <Input.TextArea rows={2} />
      </Form.Item>
      <Row gutter={12}>
        <Col xs={24} sm={8}>
          <Form.Item label="Website" name="website" rules={[{ type: "url", message: "A full address, like https://example.com" }]}>
            <Input placeholder="https://" />
          </Form.Item>
        </Col>
        <Col xs={24} sm={8}>
          <Form.Item label="Company email" name="email" rules={[{ type: "email", message: "Not a valid email address" }]}>
            <Input />
          </Form.Item>
        </Col>
        <Col xs={24} sm={8}>
          <Form.Item label="Company phone" name="phone" rules={[{ max: 30 }]}>
            <Input placeholder="+251..." />
          </Form.Item>
        </Col>
      </Row>
    </>
  );
}

/** Owner fields (prefix "owner" for the new partner form, none for "Replace owner"). */
export function OwnerFields({ names }: { names: { name: string; email: string; phone: string; title: string } }) {
  return (
    <>
      <Row gutter={12}>
        <Col xs={24} sm={12}>
          <Form.Item label="Owner's full name" name={names.name} rules={[{ required: true, message: "Enter the owner's name" }, { max: 200 }]}>
            <Input />
          </Form.Item>
        </Col>
        <Col xs={24} sm={12}>
          <Form.Item label="Owner's job title" name={names.title} rules={[{ max: 100 }]}>
            <Input placeholder="For example CEO" />
          </Form.Item>
        </Col>
      </Row>
      <Row gutter={12}>
        <Col xs={24} sm={12}>
          <Form.Item
            label="Owner's email"
            name={names.email}
            extra="They sign in to the partner portal with a code sent to this address."
            rules={[{ required: true, message: "Enter the owner's email" }, { type: "email", message: "Not a valid email address" }]}
          >
            <Input />
          </Form.Item>
        </Col>
        <Col xs={24} sm={12}>
          <Form.Item label="Owner's phone" name={names.phone} rules={[{ max: 30 }]}>
            <Input placeholder="+251..." />
          </Form.Item>
        </Col>
      </Row>
    </>
  );
}

export function PartnerCreatePage() {
  const navigate = useNavigate();
  const canWrite = useCan("write");
  const [form] = Form.useForm<NewPartnerValues>();
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  if (!canWrite) return <Alert type="warning" showIcon message="Your role can view partners but not add them." />;

  const submit = async (values: NewPartnerValues) => {
    setBusy(true);
    setError(null);
    try {
      const created = await api<Partner>("partners", { method: "POST", body: newPartnerBody(values) });
      navigate(`/partners/${created.id}`);
    } catch (e) {
      setError(e);
      applyApiError(form, e, NEW_PARTNER_FIELD_MAP);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div style={{ maxWidth: 820 }}>
      <PageHeading title="New partner" subtitle="A company that will run mini apps, and the one person who owns its account" extra={<Link to="/partners">All partners</Link>} />
      <ErrorAlert error={error} title="Could not add the partner" />
      <Form form={form} layout="vertical" onFinish={submit} initialValues={{ country: "ET" }}>
        <Card size="small" title="Company (KYC details)" style={{ marginBottom: 12 }}>
          <CompanyFields />
        </Card>
        <Card size="small" title="Owner" style={{ marginBottom: 12 }}>
          <Typography.Paragraph type="secondary">
            The owner gets an email invitation to the partner portal. They sign in with an emailed code and an authenticator app, then add their own team.
          </Typography.Paragraph>
          <OwnerFields names={{ name: "ownerName", email: "ownerEmail", phone: "ownerPhone", title: "ownerTitle" }} />
        </Card>
        <Space>
          <Button type="primary" htmlType="submit" loading={busy}>
            Add partner and invite the owner
          </Button>
          <Button onClick={() => navigate("/partners")}>Cancel</Button>
        </Space>
      </Form>
    </div>
  );
}
