import { useQueryClient } from "@tanstack/react-query";
import { Alert, Button, Card, Checkbox, Form, Input, Radio, Select, Space, Switch, Typography } from "antd";
import { useEffect, useMemo, useState } from "react";
import { useNavigate, useSearchParams } from "react-router";
import { useMe } from "../../auth/MeContext";
import { Forbidden, PageHeader, useAppName } from "../../components/common";
import { fill, label, s } from "../../i18n";
import { appsWith, isSuspended } from "../../lib/abilities";
import { api } from "../../lib/client";
import { ApiError, describeError, splitFieldErrors } from "../../lib/errors";
import { fromMinor } from "../../lib/format";
import { useApiQuery } from "../../lib/hooks";
import { ACTIVITY_RANGES, ACTIVITY_TYPES, buildPayload, CHANNELS, REQUEST_TYPES, STATUS_TARGETS } from "../../lib/requests";
import { CURRENCIES, type AppConfig, type Capability, type ChangeRequest, type RequestType } from "../../lib/types";

/** Form fields per request type (server field names after "payload." map onto these). */
export const FIELDS_BY_TYPE: Record<RequestType, string[]> = {
  CAPABILITY_GRANT: ["capability", "purposeEn", "purposeAm", "purposeOm"],
  CAPABILITY_REVOKE: ["capability"],
  NOTIFICATION_LIMITS: ["channel", "maxPerUserPerDay", "maxPerDay", "maxDistinctUsersPerDay", "maxTotal"],
  ACTIVITY_SETTINGS: ["enabled", "allowedTypes", "maxCards", "maxHours", "minRefreshSeconds", "maxCardBytes", "feedUrl", "answerUrl"],
  PAYMENT_SETTINGS: ["allowedCurrencies", "minAmount", "maxAmount"],
  APP_URLS: ["entryUrl", "allowedOrigins", "callbackUrl"],
  APP_IPS: ["allowedIps"],
  LISTING: ["nameEn", "nameAm", "nameOm", "descriptionEn", "descriptionAm", "descriptionOm", "category"],
  STATUS: ["target"],
};

/** Server field name -> form field name (purpose.en -> purposeEn, minAmountMinor -> minAmount). */
export function formFieldFor(serverField: string): string {
  const f = serverField.replace(/^payload\./, "");
  const map: Record<string, string> = {
    "purpose.en": "purposeEn",
    "purpose.am": "purposeAm",
    "purpose.om": "purposeOm",
    purpose: "purposeEn",
    minAmountMinor: "minAmount",
    maxAmountMinor: "maxAmount",
    name: "nameEn",
    "name.en": "nameEn",
    "name.am": "nameAm",
    "name.om": "nameOm",
    description: "descriptionEn",
    "description.en": "descriptionEn",
    "description.am": "descriptionAm",
    "description.om": "descriptionOm",
    categories: "category",
    allowedCidrs: "allowedIps",
    payload: "message",
  };
  return map[f] ?? f;
}

/** The listing as {name, description, category} with name/description as {en, am, om} (a plain string counts as English). */
export function listingNow(cfg: AppConfig | undefined): { name?: Record<string, string>; description?: Record<string, string>; category?: string } {
  const l = cfg?.listing ?? {};
  const asI18n = (v: unknown) => (typeof v === "string" ? { en: v } : ((v ?? {}) as Record<string, string>));
  const category = Array.isArray(l.category) ? l.category[0] : l.category;
  return { name: asI18n(l.name), description: asI18n(l.description), category: category ?? "" };
}

/** Current values of the app, so the form starts from what is set now. */
function initialFor(type: RequestType, cfg: AppConfig | undefined, channel?: string): Record<string, unknown> {
  if (!cfg) return {};
  switch (type) {
    case "NOTIFICATION_LIMITS": {
      const l = cfg.notificationLimits?.find((x) => x.channel === (channel ?? "IN_APP"));
      const v = (n: number | null | undefined) => (n === null || n === undefined ? "" : String(n));
      return { channel: channel ?? "IN_APP", maxPerUserPerDay: v(l?.maxPerUserPerDay), maxPerDay: v(l?.maxPerDay), maxDistinctUsersPerDay: v(l?.maxDistinctUsersPerDay), maxTotal: v(l?.maxTotal) };
    }
    case "ACTIVITY_SETTINGS": {
      const a = cfg.activitySettings;
      if (!a) return { enabled: false, allowedTypes: [] };
      return { enabled: a.enabled, allowedTypes: a.allowedTypes, maxCards: String(a.maxCards), maxHours: String(a.maxHours), minRefreshSeconds: String(a.minRefreshSeconds), maxCardBytes: String(a.maxCardBytes), feedUrl: a.feedUrl ?? "", answerUrl: a.answerUrl ?? "" };
    }
    case "PAYMENT_SETTINGS": {
      const p = cfg.paymentSettings;
      const cur = p?.allowedCurrencies?.[0] ?? "USD";
      return { allowedCurrencies: p?.allowedCurrencies ?? [], minAmount: fromMinor(p?.minAmountMinor, cur), maxAmount: fromMinor(p?.maxAmountMinor, cur) };
    }
    case "APP_IPS":
      return { allowedIps: (cfg.allowedIps ?? []).join("\n") };
    case "STATUS":
      return { target: cfg.status === "LIVE" ? "PAUSED" : "LIVE" };
    case "LISTING": {
      const l = listingNow(cfg);
      const name = (l.name ?? {}) as Record<string, string>;
      const description = (l.description ?? {}) as Record<string, string>;
      return {
        nameEn: name.en ?? "",
        nameAm: name.am ?? "",
        nameOm: name.om ?? "",
        descriptionEn: description.en ?? "",
        descriptionAm: description.am ?? "",
        descriptionOm: description.om ?? "",
        category: l.category ?? "",
      };
    }
    default:
      return {};
  }
}

export function NewRequestPage() {
  const { me } = useMe();
  const navigate = useNavigate();
  const client = useQueryClient();
  const appName = useAppName();
  const [params] = useSearchParams();
  const [form] = Form.useForm();
  const allowedApps = appsWith(me, "requests.write");
  const [appId, setAppId] = useState<string | undefined>(() => {
    const p = params.get("appId");
    return p && allowedApps.includes(p) ? p : allowedApps.length === 1 ? allowedApps[0] : undefined;
  });
  const [type, setType] = useState<RequestType | undefined>(() => {
    const t = params.get("type") as RequestType | null;
    return t && REQUEST_TYPES.includes(t) ? t : undefined;
  });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [rest, setRest] = useState<string[]>([]);
  const cfg = useApiQuery<AppConfig>(["apps", appId, "config"], `apps/${appId}`, undefined, { enabled: Boolean(appId) });
  const caps = useApiQuery<Capability[]>(["apps", appId, "capabilities"], `apps/${appId}/capabilities`, undefined, { enabled: Boolean(appId) && (type === "CAPABILITY_GRANT" || type === "CAPABILITY_REVOKE") });
  const channel = Form.useWatch("channel", form) as string | undefined;
  const currencies = Form.useWatch("allowedCurrencies", form) as string[] | undefined;

  // start the form from the app's current values whenever the app or type changes
  useEffect(() => {
    if (!type) return;
    form.resetFields();
    const capability = params.get("capability");
    form.setFieldsValue({ ...initialFor(type, cfg.data), ...(capability ? { capability } : {}), message: "" });
    setError(null);
    setRest([]);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [type, appId, cfg.data]);

  // a different channel: show that channel's current limits
  useEffect(() => {
    if (type === "NOTIFICATION_LIMITS" && channel && cfg.data) form.setFieldsValue(initialFor(type, cfg.data, channel));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [channel]);

  const capOptions = useMemo(() => {
    const rows = caps.data ?? [];
    const wanted = type === "CAPABILITY_REVOKE" ? rows.filter((c) => c.state === "GRANTED") : rows.filter((c) => c.state !== "GRANTED");
    return wanted.map((c) => ({ value: c.key, label: `${c.label} (${c.key})` }));
  }, [caps.data, type]);

  if (!allowedApps.length || isSuspended(me)) return <Forbidden text={s.requests.noAppsToRequest} />;

  const submit = async () => {
    if (!appId || !type) return;
    const values = form.getFieldsValue(true) as Record<string, unknown>;
    const built = buildPayload(type, values, type === "LISTING" ? listingNow(cfg.data) : undefined);
    form.setFields(FIELDS_BY_TYPE[type].map((name) => ({ name, errors: built.errors[name] ? [built.errors[name]] : [] })));
    if (Object.keys(built.errors).length) return;
    setBusy(true);
    setError(null);
    setRest([]);
    try {
      const message = String(values.message ?? "").trim();
      const created = await api<ChangeRequest>("requests", { method: "POST", body: { appId, type, payload: built.payload, ...(message ? { message } : {}) } });
      await client.invalidateQueries({ queryKey: ["p", "requests"] });
      navigate(created?.id ? `/requests/${created.id}` : "/requests", { replace: true, state: { flash: s.requests.submitted } });
    } catch (e) {
      setError(describeError(e));
      if (e instanceof ApiError) {
        const mapped: Record<string, string> = {};
        for (const [k, v] of Object.entries(e.fields)) mapped[formFieldFor(k)] = v;
        const split = splitFieldErrors(new ApiError(e.status, e.code, mapped), FIELDS_BY_TYPE[type]);
        form.setFields(Object.entries(split.byField).map(([name, msg]) => ({ name, errors: [msg] })));
        setRest(split.rest);
      }
    } finally {
      setBusy(false);
    }
  };

  const f = s.requests.fields;
  const numberInput = (name: string, title: string, extra?: string) => (
    <Form.Item key={name} name={name} label={title} extra={extra}>
      <Input inputMode="numeric" style={{ maxWidth: 220 }} />
    </Form.Item>
  );

  return (
    <>
      <PageHeader title={s.requests.newRequest} />
      <Card style={{ maxWidth: 820 }}>
        <Form form={form} layout="vertical" onFinish={submit} requiredMark={false}>
          <Form.Item label={s.common.app} required>
            <Select
              value={appId}
              onChange={(v) => setAppId(v)}
              placeholder={s.requests.chooseApp}
              options={allowedApps.map((id) => ({ value: id, label: appName(id) }))}
              aria-label={s.common.app}
            />
          </Form.Item>
          <Form.Item label={s.requests.type} required>
            <Select
              value={type}
              onChange={(v) => setType(v)}
              placeholder={s.requests.chooseType}
              options={REQUEST_TYPES.map((t) => ({ value: t, label: label(s.requests.types, t) }))}
              aria-label={s.requests.type}
            />
          </Form.Item>
          {type ? <Alert type="info" showIcon style={{ marginBottom: 16 }} message={s.requests.typeHelp[type]} /> : null}

          {appId && type === "CAPABILITY_GRANT" && (
            <>
              <Form.Item name="capability" label={f.capability}>
                <Select options={capOptions} loading={caps.isPending} showSearch optionFilterProp="label" aria-label={f.capability} />
              </Form.Item>
              <Form.Item name="purposeEn" label={f.purposeEn} extra={f.purposeHint}>
                <Input.TextArea rows={2} maxLength={200} showCount />
              </Form.Item>
              <Form.Item name="purposeAm" label={f.purposeAm}>
                <Input.TextArea rows={2} maxLength={200} showCount />
              </Form.Item>
              <Form.Item name="purposeOm" label={f.purposeOm}>
                <Input.TextArea rows={2} maxLength={200} showCount />
              </Form.Item>
            </>
          )}

          {appId && type === "CAPABILITY_REVOKE" && (
            <Form.Item name="capability" label={f.capability}>
              <Select options={capOptions} loading={caps.isPending} aria-label={f.capability} />
            </Form.Item>
          )}

          {appId && type === "NOTIFICATION_LIMITS" && (
            <>
              <Form.Item name="channel" label={f.channel}>
                <Radio.Group options={CHANNELS.map((c) => ({ value: c, label: c }))} optionType="button" />
              </Form.Item>
              <Typography.Paragraph type="secondary">{f.emptyUnlimited}</Typography.Paragraph>
              {numberInput("maxPerUserPerDay", s.apps.limits.perUserPerDay)}
              {numberInput("maxPerDay", s.apps.limits.perDay)}
              {numberInput("maxDistinctUsersPerDay", s.apps.limits.distinctUsersPerDay)}
              {numberInput("maxTotal", s.apps.limits.total)}
            </>
          )}

          {appId && type === "ACTIVITY_SETTINGS" && (
            <>
              <Form.Item name="enabled" label={f.enabled} valuePropName="checked">
                <Switch />
              </Form.Item>
              <Form.Item name="allowedTypes" label={f.allowedTypes}>
                <Checkbox.Group options={ACTIVITY_TYPES.map((t) => ({ value: t, label: t }))} />
              </Form.Item>
              {Object.entries(ACTIVITY_RANGES).map(([name, [min, max]]) =>
                numberInput(name, (s.apps.limits as Record<string, string>)[name] ?? name, `${min} - ${max}`),
              )}
              <Form.Item name="feedUrl" label={s.apps.limits.feedUrl} extra={f.httpsHint}>
                <Input placeholder="https://" />
              </Form.Item>
              <Form.Item name="answerUrl" label={s.apps.limits.answerUrl} extra={f.httpsHint}>
                <Input placeholder="https://" />
              </Form.Item>
            </>
          )}

          {appId && type === "PAYMENT_SETTINGS" && (
            <>
              <Form.Item name="allowedCurrencies" label={f.allowedCurrencies}>
                <Checkbox.Group options={CURRENCIES.map((c) => ({ value: c, label: c }))} />
              </Form.Item>
              <Form.Item name="minAmount" label={f.minAmount} extra={fill(f.amountHint, { currency: currencies?.[0] ?? "USD" })}>
                <Input inputMode="decimal" style={{ maxWidth: 220 }} />
              </Form.Item>
              <Form.Item name="maxAmount" label={f.maxAmount} extra={fill(f.amountHint, { currency: currencies?.[0] ?? "USD" })}>
                <Input inputMode="decimal" style={{ maxWidth: 220 }} />
              </Form.Item>
            </>
          )}

          {appId && type === "APP_URLS" && (
            <>
              <Form.Item name="entryUrl" label={f.entryUrl} extra={f.httpsHint}>
                <Input placeholder={cfg.data?.entryUrl ?? "https://"} />
              </Form.Item>
              <Form.Item name="allowedOrigins" label={f.allowedOrigins}>
                <Input.TextArea rows={3} placeholder={(cfg.data?.allowedOrigins ?? []).join("\n") || "https://app.example.com"} />
              </Form.Item>
              <Form.Item name="callbackUrl" label={f.callbackUrl} extra={f.httpsHint}>
                <Input placeholder={cfg.data?.callbackUrl ?? "https://"} />
              </Form.Item>
            </>
          )}

          {appId && type === "APP_IPS" && (
            <Form.Item name="allowedIps" label={f.allowedIps} extra={f.ipHint}>
              <Input.TextArea rows={5} placeholder={"203.0.113.10\n198.51.100.0/24"} />
            </Form.Item>
          )}

          {appId && type === "LISTING" && (
            <>
              <Form.Item name="nameEn" label={f.name}>
                <Input maxLength={100} />
              </Form.Item>
              <Form.Item name="nameAm" label={f.nameAm}>
                <Input maxLength={100} />
              </Form.Item>
              <Form.Item name="nameOm" label={f.nameOm}>
                <Input maxLength={100} />
              </Form.Item>
              <Form.Item name="descriptionEn" label={f.description}>
                <Input.TextArea rows={3} maxLength={1000} showCount />
              </Form.Item>
              <Form.Item name="descriptionAm" label={f.descriptionAm}>
                <Input.TextArea rows={3} maxLength={1000} showCount />
              </Form.Item>
              <Form.Item name="descriptionOm" label={f.descriptionOm}>
                <Input.TextArea rows={3} maxLength={1000} showCount />
              </Form.Item>
              <Form.Item name="category" label={f.category}>
                <Input maxLength={40} />
              </Form.Item>
            </>
          )}

          {appId && type === "STATUS" && (
            <Form.Item name="target" label={f.target}>
              <Radio.Group options={STATUS_TARGETS.map((t) => ({ value: t, label: label(s.status, t) }))} optionType="button" />
            </Form.Item>
          )}

          {appId && type && (
            <Form.Item name="message" label={s.requests.message} extra={s.requests.messageHint}>
              <Input.TextArea rows={3} maxLength={1000} />
            </Form.Item>
          )}

          {error ? (
            <Alert
              type="error"
              showIcon
              style={{ marginBottom: 12 }}
              message={error}
              description={rest.length ? rest.join("; ") : undefined}
            />
          ) : null}
          <Space>
            <Button type="primary" htmlType="submit" loading={busy} disabled={!appId || !type}>
              {s.requests.submit}
            </Button>
            <Button onClick={() => navigate(-1)}>{s.common.cancel}</Button>
          </Space>
        </Form>
      </Card>
    </>
  );
}
