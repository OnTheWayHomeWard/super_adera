import { Breadcrumb, Card, Col, Descriptions, Empty, Row, Timeline } from "antd";
import { Link, useParams } from "react-router";
import { AppName, Loadable, Money, PageHeader, StatusTag } from "../../components/common";
import { label, s } from "../../i18n";
import { formatTime, i18nText } from "../../lib/format";
import { useApiQuery } from "../../lib/hooks";
import { payoutPhrase } from "../../lib/money";
import type { Transaction } from "../../lib/types";

/** The timeline from the server, or one built from the payment's own dates when the server sends none. */
export function timelineOf(tx: Transaction): { at: string; text: string }[] {
  if (tx.timeline?.length) {
    return tx.timeline.map((t) => ({ at: t.at, text: [t.event ?? label(s.status, t.type ?? t.status ?? ""), t.note].filter(Boolean).join(" - ") }));
  }
  const out: { at: string; text: string }[] = [];
  if (tx.createdAt) out.push({ at: tx.createdAt, text: label(s.status, "CREATED") });
  if (tx.paidAt) out.push({ at: tx.paidAt, text: label(s.status, "PAID") });
  if (tx.availableAt) out.push({ at: tx.availableAt, text: s.money.tx.availableAt });
  return out;
}

export function TransactionDetailPage() {
  const { paymentId = "" } = useParams();
  const q = useApiQuery<Transaction>(["money", "transaction", paymentId], `money/transactions/${paymentId}`);
  const t = s.money.tx;
  return (
    <>
      <Breadcrumb style={{ marginBottom: 8 }} items={[{ title: <Link to="/money/transactions">{s.money.tabs.transactions}</Link> }, { title: paymentId.slice(0, 8) }]} />
      <Loadable q={q}>
        {(tx) => (
          <>
            <PageHeader title={<code>{tx.orderRef}</code>} sub={<StatusTag status={tx.status} />} />
            <Row gutter={[16, 16]}>
              <Col xs={24} lg={14}>
                <Card>
                  <Descriptions column={1} size="small">
                    <Descriptions.Item label={t.paymentId}>
                      <code className="wrap-anywhere">{tx.paymentId}</code>
                    </Descriptions.Item>
                    <Descriptions.Item label={s.common.app}>
                      <AppName appId={tx.appId} />
                    </Descriptions.Item>
                    {tx.description ? <Descriptions.Item label={s.apps.overview.description}>{i18nText(tx.description)}</Descriptions.Item> : null}
                    <Descriptions.Item label={t.gross}>
                      <Money minor={tx.amount} currency={tx.currency} />
                    </Descriptions.Item>
                    <Descriptions.Item label={t.fee}>
                      <Money minor={tx.fee} currency={tx.currency} />
                    </Descriptions.Item>
                    <Descriptions.Item label={t.net}>
                      <Money minor={tx.net} currency={tx.currency} strong />
                    </Descriptions.Item>
                    <Descriptions.Item label={t.method}>{tx.method ?? "-"}</Descriptions.Item>
                    <Descriptions.Item label={t.card}>{tx.cardLast4 ? `${tx.cardBrand ?? ""} •••• ${tx.cardLast4}` : "-"}</Descriptions.Item>
                    <Descriptions.Item label={s.common.date}>{formatTime(tx.createdAt)}</Descriptions.Item>
                    <Descriptions.Item label={t.paidAt}>{formatTime(tx.paidAt)}</Descriptions.Item>
                    <Descriptions.Item label={t.availableAt}>{formatTime(tx.availableAt)}</Descriptions.Item>
                    <Descriptions.Item label={t.withdrawal}>
                      <span data-testid="tx-payout">
                        {payoutPhrase(tx)}
                        {tx.payout?.reference ? (
                          <>
                            {" "}
                            <code className="wrap-anywhere">{tx.payout.reference}</code>
                          </>
                        ) : null}
                        {tx.payout?.paidAt ? <span className="muted"> · {formatTime(tx.payout.paidAt)}</span> : null}
                        {tx.withdrawalId ? (
                          <>
                            {" · "}
                            <Link to="/money/withdrawals">{s.money.tabs.withdrawals}</Link>
                          </>
                        ) : null}
                      </span>
                    </Descriptions.Item>
                  </Descriptions>
                </Card>
              </Col>
              <Col xs={24} lg={10}>
                <Card title={t.timeline}>
                  {timelineOf(tx).length ? (
                    <Timeline items={timelineOf(tx).map((e) => ({ children: <><div>{e.text}</div><div className="muted" style={{ fontSize: 12 }}>{formatTime(e.at)}</div></> }))} />
                  ) : (
                    <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} />
                  )}
                </Card>
              </Col>
            </Row>
          </>
        )}
      </Loadable>
    </>
  );
}
