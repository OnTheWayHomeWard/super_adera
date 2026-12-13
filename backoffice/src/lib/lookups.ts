/** Names for ids that screens show next to each other: apps (registry) and partner companies (partner-service). */
import { appLabel, shortId } from "./format";
import { useApiQuery } from "./hooks";
import { cursorPage, partnerName } from "./partners";
import type { AppView, Partner } from "./types";

export function useAppLookup() {
  const apps = useApiQuery<AppView[]>(["apps"], "apps");
  const byId = new Map((apps.data ?? []).map((a) => [a.id, a]));
  return {
    apps: apps.data ?? [],
    loading: apps.isLoading,
    nameOf: (id: string | null | undefined) => (id ? appLabel(byId.get(id), shortId(id)) : "-"),
    options: (apps.data ?? []).map((a) => ({ value: a.id, label: appLabel(a, a.id) })),
  };
}

/** The first page of partners (the server's default page size), enough to name them in queues and filters. */
export function usePartnerLookup() {
  const q = useApiQuery<unknown>(["partners", "lookup"], "partners");
  const partners = cursorPage<Partner>(q.data).items;
  const byId = new Map(partners.map((p) => [p.id, p]));
  return {
    partners,
    loading: q.isLoading,
    nameOf: (id: string | null | undefined, given?: string | null) => given || (id ? partnerName(byId.get(id), shortId(id)) : "-"),
    options: partners.map((p) => ({ value: p.id, label: partnerName(p, p.id) })),
  };
}
