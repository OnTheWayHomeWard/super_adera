import { Tabs } from "antd";
import { useLocation, useNavigate } from "react-router";
import { useMe } from "../../auth/MeContext";
import { Forbidden, PageHeader } from "../../components/common";
import { s } from "../../i18n";
import { canAnywhere, isOwner } from "../../lib/abilities";
import { BalancesTab } from "./BalancesTab";
import { PayoutAccountsTab } from "./PayoutAccountsTab";
import { StatementTab } from "./StatementTab";
import { TransactionsTab } from "./TransactionsTab";
import { WithdrawalsTab } from "./WithdrawalsTab";

const TABS = [
  { key: "", label: s.money.tabs.balances },
  { key: "transactions", label: s.money.tabs.transactions },
  { key: "statement", label: s.money.tabs.statement },
  { key: "withdrawals", label: s.money.tabs.withdrawals },
  { key: "payout-accounts", label: s.money.tabs.accounts },
] as const;

/** Money: balances, transactions, statement, withdrawals and payout accounts, one address each (/money/<tab>). */
export function MoneyPage() {
  const { me } = useMe();
  const navigate = useNavigate();
  const { pathname } = useLocation();
  const current = pathname.split("/")[2] ?? "";
  const readMoney = canAnywhere(me, "money.read");
  if (!readMoney && !isOwner(me)) return <Forbidden />;
  const content: Record<string, React.ReactNode> = {
    "": <BalancesTab />,
    transactions: <TransactionsTab />,
    statement: <StatementTab />,
    withdrawals: <WithdrawalsTab />,
    "payout-accounts": <PayoutAccountsTab />,
  };
  const active = current in content ? current : "";
  return (
    <>
      <PageHeader title={s.money.title} />
      <Tabs
        activeKey={active}
        onChange={(key) => navigate(key ? `/money/${key}` : "/money")}
        items={TABS.map((t) => ({ key: t.key, label: t.label, children: active === t.key ? content[t.key] : null }))}
      />
    </>
  );
}
