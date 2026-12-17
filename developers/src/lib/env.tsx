// The environment the docs show values for (<Placeholder name="ADERA_API" />). Sandbox is live; production is coming.
import { createContext, useContext, useState, type ReactNode } from "react";
import { readStore, writeStore } from "./storage.ts";

export type EnvName = "sandbox" | "production";
export const ENV_KEY = "adera-dev-env";

export const ENVIRONMENTS: Record<EnvName, { label: string; values: Record<string, string> }> = {
  sandbox: {
    label: "Sandbox",
    values: { ADERA_API: "http://157.245.133.250:9080" },
  },
  production: {
    label: "Production",
    values: { ADERA_API: "https://api.adera.et (coming)" },
  },
};

interface EnvCtx {
  env: EnvName;
  setEnv: (e: EnvName) => void;
}

const Ctx = createContext<EnvCtx>({ env: "sandbox", setEnv: () => undefined });

export function EnvProvider({ children }: { children: ReactNode }) {
  const [env, set] = useState<EnvName>(() => (readStore(ENV_KEY) === "production" ? "production" : "sandbox"));
  const setEnv = (e: EnvName) => {
    writeStore(ENV_KEY, e);
    set(e);
  };
  return <Ctx.Provider value={{ env, setEnv }}>{children}</Ctx.Provider>;
}

export function useEnv(): EnvCtx {
  return useContext(Ctx);
}

export function envValue(env: EnvName, name: string): string | undefined {
  return ENVIRONMENTS[env].values[name];
}
