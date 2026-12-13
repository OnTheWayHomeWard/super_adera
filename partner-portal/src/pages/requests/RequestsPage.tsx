import { Alert, Card } from "antd";
import { useLocation } from "react-router";
import { PageHeader } from "../../components/common";
import { RequestsTable } from "../../components/RequestsTable";
import { s } from "../../i18n";

export function RequestsPage() {
  const flash = (useLocation().state as { flash?: string } | null)?.flash;
  return (
    <>
      <PageHeader title={s.requests.title} />
      {flash ? <Alert type="success" showIcon closable style={{ marginBottom: 16 }} message={flash} /> : null}
      <Card>
        <RequestsTable />
      </Card>
    </>
  );
}
