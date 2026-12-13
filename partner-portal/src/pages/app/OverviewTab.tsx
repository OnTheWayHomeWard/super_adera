import { Card, Col, Row, Space, Table } from "antd";
import { Field, ListText, Loadable, StatusTag } from "../../components/common";
import { RequestButton } from "../../components/RequestButton";
import { s } from "../../i18n";
import { i18nText } from "../../lib/format";
import { useApiQuery } from "../../lib/hooks";
import type { AppConfig, Environment } from "../../lib/types";

export function useAppConfig(appId: string) {
  return useApiQuery<AppConfig>(["apps", appId, "config"], `apps/${appId}`);
}

function categoryText(c: string | string[] | null | undefined): string {
  if (!c) return "-";
  return Array.isArray(c) ? c.join(", ") : c;
}

export function OverviewTab({ appId }: { appId: string }) {
  const q = useAppConfig(appId);
  const o = s.apps.overview;
  return (
    <Loadable q={q}>
      {(cfg) => (
        <Row gutter={[16, 16]}>
          <Col xs={24} xl={12}>
            <Card title={o.status} extra={<RequestButton appId={appId} type="STATUS" text={o.changeStatus} size="small" />}>
              <StatusTag status={cfg.status} />
            </Card>
          </Col>
          <Col xs={24} xl={12}>
            <Card title={o.listing} extra={<RequestButton appId={appId} type="LISTING" text={o.changeListing} size="small" />}>
              <Field name={o.name}>{i18nText(cfg.listing?.name) || "-"}</Field>
              <Field name={o.description}>{i18nText(cfg.listing?.description) || "-"}</Field>
              <Field name={o.category}>{categoryText(cfg.listing?.category)}</Field>
              <Field name={o.languages}>
                <ListText items={cfg.listing?.languages} />
              </Field>
            </Card>
          </Col>
          <Col xs={24} xl={12}>
            <Card title={o.entryUrl} extra={<RequestButton appId={appId} type="APP_URLS" text={o.changeUrls} size="small" />}>
              <Field name={o.entryUrl}>{cfg.entryUrl || s.common.notSet}</Field>
              <Field name={o.allowedOrigins}>
                <ListText items={cfg.allowedOrigins} />
              </Field>
              <Field name={o.callbackUrl}>{cfg.callbackUrl || s.common.notSet}</Field>
            </Card>
          </Col>
          <Col xs={24} xl={12}>
            <Card title={o.allowedIps} extra={<RequestButton appId={appId} type="APP_IPS" text={o.changeIps} size="small" />}>
              <ListText items={cfg.allowedIps} />
            </Card>
          </Col>
          <Col span={24}>
            <Card title={o.environments}>
              <Table<Environment>
                size="small"
                rowKey="environment"
                pagination={false}
                dataSource={cfg.environments ?? []}
                scroll={{ x: true }}
                columns={[
                  {
                    title: o.environment,
                    dataIndex: "environment",
                    render: (v: string, r) => (
                      <Space>
                        {v}
                        {r.active || (cfg.environment && cfg.environment === v) ? <StatusTag status="ACTIVE" /> : null}
                      </Space>
                    ),
                  },
                  { title: o.envCidrs, render: (_, r) => <ListText items={r.allowedCidrs ?? r.allowedIps} /> },
                  { title: o.envCallback, dataIndex: "callbackUrl", render: (v: string | null) => v || s.common.notSet },
                ]}
              />
            </Card>
          </Col>
        </Row>
      )}
    </Loadable>
  );
}
