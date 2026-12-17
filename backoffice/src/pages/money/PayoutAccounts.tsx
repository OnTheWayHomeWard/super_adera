import { Segmented, Select, Space, Table, Tag, Typography } from "antd";
import { Link, useSearchParams } from "react-router";
import { ConfirmButton, ErrorAlert, LoadMore, PageHeading, RoleGate, StatusTag } from "../../components/common";
import { api } from "../../lib/client";
import { useCursorList } from "../../lib/hooks";
import { usePartnerLookup } from "../../lib/lookups";
import { accountText, usableFromText } from "../../lib/money";
import type { PayoutAccount } from "../../lib/types";

const REJECT = { label: "Reason (the partner reads this)", minLength: 3, required: true, maxLength: 500 };
const NOTE = { label: "Note (optional)", minLength: 3, required: false, maxLength: 500 };
const FILTERS = [
  { value: "PENDING_APPROVAL", label: "Waiting for approval" },
  { value: "APPROVED", label: "Approved" },
  { value: "REJECTED", label: "Rejected" },
  { value: "NEEDS_STRIPE_ONBOARDING", label: "Stripe set-up not finished" },
  { value: "ANY", label: "All" },
];

export function PayoutAccountsPage() {
  const [params, setParams] = useSearchParams();
  const status = params.get("status") ?? "PENDING_APPROVAL";
  const partnerId = params.get("partnerId") ?? undefined;
  const partners = usePartnerLookup();
  const list = useCursorList<PayoutAccount>(["payout-accounts", "list"], "payout-accounts", { status: status === "ANY" ? undefined : status, partnerId });
  const rows = partnerId ? list.rows.filter((a) => a.partnerId === partnerId) : list.rows;
  const setFilter = (key: string, value: string | undefined) => {
    const next = new URLSearchParams(params);
    if (value) next.set(key, value);
    else next.delete(key);
    setParams(next, { replace: true });
  };
  const act = async (a: PayoutAccount, action: "approve" | "reject", body: Record<string, unknown>) => {
    await api(`payout-accounts/${a.id}/${action}`, { method: "POST", body });
    await list.refetch();
  };

  return (
    <div>
      <PageHeading title="Payout accounts" subtitle="Where partners want their money sent: their Stripe account for USD, a bank account for ETB" />
      <Typography.Paragraph type="secondary" style={{ maxWidth: 900 }}>
        Payouts are automatic and go to the partner's default approved account for the currency. <b>Bank accounts (ETB)</b>: check that the account belongs to the company (the account
        holder matches the legal name) before you approve. <b>Stripe accounts (USD)</b> are approved automatically once Stripe has verified the partner and activated transfers; reject one
        to stop payouts to it. A changed account can be used 48 hours after approval, so a stolen sign-in cannot redirect money at once. Approving an account pays out the money the
        partner's apps hold in that currency.
      </Typography.Paragraph>
      <Space wrap style={{ marginBottom: 12 }}>
        <Segmented aria-label="Status" value={status} options={FILTERS} onChange={(v) => setFilter("status", String(v))} />
        <Select aria-label="Partner" allowClear showSearch optionFilterProp="label" placeholder="All partners" style={{ width: 240 }} value={partnerId} options={partners.options} onChange={(v) => setFilter("partnerId", v)} />
      </Space>
      <ErrorAlert error={list.error} title="Could not load the payout accounts" />
      <Table<PayoutAccount>
        size="small"
        rowKey="id"
        loading={list.isLoading}
        pagination={false}
        dataSource={rows}
        scroll={{ x: "max-content" }}
        locale={{ emptyText: status === "PENDING_APPROVAL" ? "Nothing waiting for approval." : "No payout accounts here." }}
        columns={[
          { title: "Partner", render: (_, a) => <Link to={`/partners/${a.partnerId}?tab=money`}>{partners.nameOf(a.partnerId, a.partnerName)}</Link> },
          { title: "Currency", dataIndex: "currency" },
          { title: "Kind", render: (_, a) => (a.kind === "STRIPE" ? "Stripe" : "Bank") },
          {
            title: "Account",
            render: (_, a) => (
              <span>
                {accountText(a)} {a.isDefault && <Tag color="blue">default</Tag>}
              </span>
            ),
          },
          { title: "Status", render: (_, a) => <StatusTag value={a.status} /> },
          { title: "Usable", render: (_, a) => (a.status === "APPROVED" || a.usableFrom ? usableFromText(a) : <Typography.Text type="secondary">-</Typography.Text>) },
          { title: "Note", render: (_, a) => a.statusNote ?? a.rejectReason ?? "" },
          {
            title: "",
            render: (_, a) => (
              <RoleGate ability="write">
                <Space size={4}>
                  {a.status === "PENDING_APPROVAL" && (
                    <ConfirmButton
                      label="Approve"
                      type="primary"
                      title={`Approve ${accountText(a)}?`}
                      okText="Approve"
                      description="Automatic payouts start going to it (48 hours from now when it replaces an earlier account), and what the partner's apps hold in this currency is paid out."
                      reason={NOTE}
                      onConfirm={(note) => act(a, "approve", { note: note || null })}
                    />
                  )}
                  {(a.status === "PENDING_APPROVAL" || a.status === "APPROVED") && (
                    <ConfirmButton label="Reject" danger title={`Reject ${accountText(a)}?`} okText="Reject" description="No more payouts go to it (automatic or requested); the partner sees your reason. Their money stays in the apps' balance." reason={REJECT} onConfirm={(reason) => act(a, "reject", { reason })} />
                  )}
                </Space>
              </RoleGate>
            ),
          },
        ]}
      />
      <LoadMore hasNextPage={!!list.hasNextPage} isFetchingNextPage={list.isFetchingNextPage} fetchNextPage={list.fetchNextPage} />
    </div>
  );
}
