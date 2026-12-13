import { useInfiniteQuery, useMutation, useQuery, useQueryClient, type QueryKey } from "@tanstack/react-query";
import { api, type Query, type RequestOptions } from "./client";
import type { Paged } from "./types";

/** Reads one partner API path. The key should name what is read so later writes can refresh it. */
export function useApiQuery<T>(key: QueryKey, path: string, query?: Query, options: { enabled?: boolean } = {}) {
  return useQuery({
    queryKey: ["p", ...key, query ?? {}],
    queryFn: ({ signal }) => api<T>(path, { query, signal }),
    enabled: options.enabled ?? true,
  });
}

/**
 * A cursor-paged list ({items, nextCursor}); also accepts a bare array (one page). `extra` keeps the first page's
 * other fields (for example a review list's average).
 */
export function usePagedQuery<T, Extra = Record<string, unknown>>(key: QueryKey, path: string, query?: Query, options: { enabled?: boolean } = {}) {
  const q = useInfiniteQuery({
    queryKey: ["p", ...key, query ?? {}],
    queryFn: async ({ pageParam, signal }) => {
      const page = await api<Paged<T> | T[]>(path, { query: { ...(query ?? {}), cursor: pageParam ?? undefined }, signal });
      return Array.isArray(page) ? ({ items: page, nextCursor: null } as Paged<T>) : page;
    },
    initialPageParam: null as string | null,
    getNextPageParam: (last) => last?.nextCursor ?? null,
    enabled: options.enabled ?? true,
  });
  const items = (q.data?.pages ?? []).flatMap((p) => p?.items ?? []);
  const extra = (q.data?.pages?.[0] ?? {}) as unknown as Extra;
  return { ...q, items, extra };
}

/** A write. `invalidate` lists key prefixes (after "p") to refetch once it succeeds. */
export function useApiMutation<TResult = unknown, TVars = void>(build: (vars: TVars) => { path: string } & RequestOptions, invalidate: QueryKey[] = []) {
  const client = useQueryClient();
  return useMutation({
    mutationFn: async (vars: TVars) => {
      const { path, ...options } = build(vars);
      return api<TResult>(path, options);
    },
    onSuccess: async () => {
      await Promise.all(invalidate.map((key) => client.invalidateQueries({ queryKey: ["p", ...key] })));
    },
  });
}
