import { useQueryClient } from "@tanstack/react-query";
import { Alert, Button, Card, Form, Input, Space, Steps, Typography } from "antd";
import QRCode from "qrcode";
import { useCallback, useEffect, useState } from "react";
import { useLocation, useNavigate } from "react-router";
import { fill, s } from "../i18n";
import { api } from "../lib/client";
import { getConfig } from "../lib/config";
import { ApiError, describeError } from "../lib/errors";
import { KratosError, kratos, kratosErrorText, otpauthUri } from "../lib/kratos";
import { checkCodeAllowance, refusedText, sentText, type CodeAllowance } from "../lib/loginCodes";
import { consumeLoginNotice, type LoginNotice } from "../lib/notice";
import { clearSession, getSession, saveSession } from "../lib/session";
import type { Me } from "../lib/types";

type Step = "email" | "code" | "enrol" | "totp" | "finishing";

interface Enrolment {
  flowId: string;
  secret: string;
  uri: string;
  qr: string;
}

const STEP_INDEX: Record<Step, number> = { email: 0, code: 1, enrol: 2, totp: 2, finishing: 2 };

/** Builds the QR image and the setup link for a new authenticator secret (also used by the Security page). */
export async function enrolmentFor(started: { flowId: string; secret: string }, email: string): Promise<Enrolment> {
  const uri = otpauthUri(started.secret, email || "partner");
  return { ...started, uri, qr: await QRCode.toDataURL(uri, { margin: 1, width: 220 }) };
}

/**
 * Partner sign-in: email -> emailed code -> (first time) set up an authenticator app -> authenticator code.
 * Everything runs against Kratos' native flows through the gateway (see lib/kratos.ts). No passwords.
 */
export function LoginPage() {
  const navigate = useNavigate();
  const location = useLocation();
  const client = useQueryClient();
  const [step, setStep] = useState<Step>("email");
  const [email, setEmail] = useState("");
  const [flowId, setFlowId] = useState("");
  const [token, setToken] = useState("");
  const [enrolment, setEnrolment] = useState<Enrolment | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [allowance, setAllowance] = useState<CodeAllowance | null>(null);
  const [notice] = useState<LoginNotice | null>(() => consumeLoginNotice());
  const config = getConfig();
  const from = (location.state as { from?: string } | null)?.from;

  /** The authenticator step is done: check that the partner API accepts the session, then go in. */
  const finish = useCallback(
    async (sessionToken: string, who: string) => {
      setStep("finishing");
      saveSession({ token: sessionToken, aal: "aal2", email: who });
      try {
        const me = await api<Me>("me", { quiet: true });
        client.setQueryData(["p", "me"], me);
        navigate(from && from !== "/login" ? from : "/", { replace: true });
      } catch (e) {
        if (e instanceof ApiError && e.code === "aal2_required") {
          saveSession({ token: sessionToken, aal: "aal1", email: who });
          setFlowId(await kratos.startSecondFactor(sessionToken));
          setStep("totp");
        } else {
          clearSession();
          setStep("email");
        }
        setError(e instanceof ApiError && s.errors[e.code] ? s.errors[e.code] : describeError(e));
      }
    },
    [client, from, navigate],
  );

  /** After the emailed code: is this account enrolled in an authenticator app yet? */
  const chooseSecondStep = useCallback(
    async (sessionToken: string, who: string) => {
      const state = await kratos.whoami(sessionToken);
      const address = state.email ?? who;
      if (address !== who) setEmail(address);
      if (state.state === "invalid") {
        clearSession();
        throw new KratosError(401, "rejected", [s.login.sessionInvalid]);
      }
      if (state.state === "aal2") {
        await finish(sessionToken, address);
        return;
      }
      saveSession({ token: sessionToken, aal: "aal1", email: address });
      setToken(sessionToken);
      if (state.state === "aal2_required") {
        setFlowId(await kratos.startSecondFactor(sessionToken));
        setStep("totp");
      } else {
        setEnrolment(await enrolmentFor(await kratos.startEnrolment(sessionToken), address));
        setStep("enrol");
      }
    },
    [finish],
  );

  // Resume: an earlier step finished (aal1 session in this tab) but the authenticator step did not.
  useEffect(() => {
    const stored = getSession();
    if (stored && stored.aal === "aal1") {
      setBusy(true);
      setEmail(stored.email ?? "");
      chooseSecondStep(stored.token, stored.email ?? "")
        .catch((e) => setError(kratosErrorText(e)))
        .finally(() => setBusy(false));
    } else if (stored && stored.aal === "aal2") {
      navigate("/", { replace: true });
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const run = async (action: () => Promise<void>) => {
    setBusy(true);
    setError(null);
    try {
      await action();
    } catch (e) {
      if (e instanceof KratosError && e.kind === "flow_expired") setStep("email");
      setError(kratosErrorText(e));
    } finally {
      setBusy(false);
    }
  };

  const sendCode = (values: { email: string }) =>
    run(async () => {
      const address = values.email.trim().toLowerCase();
      const allowed = await checkCodeAllowance(address);
      if (allowed && !allowed.allowed) {
        setError(refusedText(allowed));
        return;
      }
      setAllowance(allowed);
      const id = await kratos.startLogin();
      await kratos.sendCode(id, address);
      setEmail(address);
      setFlowId(id);
      setStep("code");
    });

  const submitCode = (values: { code: string }) =>
    run(async () => {
      const sessionToken = await kratos.submitCode(flowId, email, values.code.trim());
      await chooseSecondStep(sessionToken, email);
    });

  const confirmEnrolment = (values: { code: string }) =>
    run(async () => {
      if (!enrolment) return;
      await kratos.confirmEnrolment(token, enrolment.flowId, values.code.trim());
      const who = await kratos.whoami(token);
      if (who.state === "aal2") {
        await finish(token, who.email ?? email);
      } else {
        setFlowId(await kratos.startSecondFactor(token));
        setStep("totp");
        setError(s.login.enrolledNextCode);
      }
    });

  const submitTotp = (values: { code: string }) =>
    run(async () => {
      try {
        const upgraded = await kratos.submitSecondFactor(token || getSession()?.token || "", flowId, values.code.trim());
        await finish(upgraded, email);
      } catch (e) {
        if (e instanceof KratosError && e.kind === "rejected") {
          try {
            setFlowId(await kratos.startSecondFactor(token || getSession()?.token || ""));
          } catch {
            // keep the old flow id; the next error will explain
          }
        }
        throw e;
      }
    });

  const startOver = () => {
    clearSession();
    setToken("");
    setEnrolment(null);
    setError(null);
    setStep("email");
  };

  return (
    <div className="login-page">
      <Card style={{ width: 460, maxWidth: "100%" }}>
        <Typography.Title level={3} style={{ marginTop: 0 }}>
          {s.appName}
        </Typography.Title>
        <Typography.Paragraph type="secondary">{s.login.subtitle}</Typography.Paragraph>
        <Steps
          size="small"
          current={STEP_INDEX[step]}
          items={[{ title: s.login.stepEmail }, { title: s.login.stepCode }, { title: s.login.stepAuthenticator }]}
          style={{ marginBottom: 16 }}
        />
        {notice ? <Alert style={{ marginBottom: 12 }} showIcon type={notice.kind} message={notice.text} /> : null}
        {error ? <Alert style={{ marginBottom: 12 }} showIcon type={error === s.login.enrolledNextCode ? "info" : "error"} message={error} /> : null}

        {step === "email" && (
          <Form layout="vertical" onFinish={sendCode} requiredMark={false}>
            <Form.Item
              label={s.login.emailLabel}
              name="email"
              rules={[
                { required: true, message: s.login.emailRequired },
                { type: "email", message: s.login.emailInvalid },
              ]}
            >
              <Input autoFocus autoComplete="username" inputMode="email" />
            </Form.Item>
            <Button type="primary" htmlType="submit" loading={busy} block>
              {s.login.sendCode}
            </Button>
            <Typography.Paragraph type="secondary" style={{ marginTop: 16, marginBottom: 0, fontSize: 13 }}>
              {s.login.noPasswords} {s.login.lostAuthenticator}
              {config.supportEmail ? (
                <>
                  {" "}
                  <a href={`mailto:${config.supportEmail}`}>{config.supportEmail}</a>
                </>
              ) : null}
            </Typography.Paragraph>
          </Form>
        )}

        {step === "code" && (
          <Form layout="vertical" onFinish={submitCode} requiredMark={false}>
            <Typography.Paragraph>{sentText(email, allowance)}</Typography.Paragraph>
            {config.devHints && (
              <Alert
                style={{ marginBottom: 12 }}
                type="info"
                message={s.login.devTitle}
                description={
                  <span>
                    {s.login.devBody}{" "}
                    {config.mailpitUrl ? (
                      <a href={config.mailpitUrl} target="_blank" rel="noreferrer">
                        Mailpit ({config.mailpitUrl})
                      </a>
                    ) : (
                      "Mailpit"
                    )}
                  </span>
                }
              />
            )}
            <CodeInput />
            <Space wrap>
              <Button type="primary" htmlType="submit" loading={busy}>
                {s.login.continue}
              </Button>
              <Button onClick={startOver} disabled={busy}>
                {s.login.otherEmail}
              </Button>
            </Space>
          </Form>
        )}

        {step === "enrol" && enrolment && (
          <Form layout="vertical" onFinish={confirmEnrolment} requiredMark={false}>
            <EnrolmentBox enrolment={enrolment} intro={<><strong>{s.login.enrolIntro}</strong> {s.login.enrolBody}</>} />
            <CodeInput label={s.login.authenticatorCodeLabel} />
            <Space wrap>
              <Button type="primary" htmlType="submit" loading={busy}>
                {s.login.confirmAndSignIn}
              </Button>
              <Button onClick={startOver} disabled={busy}>
                {s.login.startOver}
              </Button>
            </Space>
          </Form>
        )}

        {step === "totp" && (
          <Form layout="vertical" onFinish={submitTotp} requiredMark={false}>
            <Typography.Paragraph>
              {s.login.totpIntro}
              {email ? <strong>{fill(s.login.totpFor, { email })}</strong> : null}.
            </Typography.Paragraph>
            <CodeInput label={s.login.totpLabel} />
            <Space wrap>
              <Button type="primary" htmlType="submit" loading={busy}>
                {s.login.signIn}
              </Button>
              <Button onClick={startOver} disabled={busy}>
                {s.login.otherAccount}
              </Button>
            </Space>
          </Form>
        )}

        {step === "finishing" && <Typography.Paragraph>{s.login.finishing}</Typography.Paragraph>}
        {busy && step === "email" && getSession()?.aal === "aal1" ? <Typography.Paragraph>{s.login.resuming}</Typography.Paragraph> : null}
      </Card>
    </div>
  );
}

/** The QR code, the secret and the setup link of a new authenticator (sign-in and Security page). */
export function EnrolmentBox({ enrolment, intro }: { enrolment: Enrolment; intro: React.ReactNode }) {
  return (
    <>
      <Typography.Paragraph>{intro}</Typography.Paragraph>
      <div style={{ textAlign: "center" }}>
        <img src={enrolment.qr} alt={s.login.qrAlt} width={220} height={220} />
      </div>
      <Typography.Paragraph style={{ marginTop: 8 }}>
        {s.login.secret} <Typography.Text code copyable={{ text: enrolment.secret }}>{enrolment.secret}</Typography.Text>
      </Typography.Paragraph>
      <Alert style={{ marginBottom: 12 }} type="warning" showIcon message={s.login.keepSecret} />
    </>
  );
}

export function CodeInput({ label = s.login.codeLabel }: { label?: string }) {
  return (
    <Form.Item
      label={label}
      name="code"
      rules={[
        { required: true, message: s.login.codeRequired },
        { pattern: /^\d{6}$/, message: s.login.codeDigits },
      ]}
    >
      <Input autoFocus inputMode="numeric" autoComplete="one-time-code" maxLength={6} style={{ letterSpacing: 4, fontSize: 18 }} />
    </Form.Item>
  );
}
