export const APP_TABS = ["overview", "capabilities", "limits", "users", "reviews", "reports", "requests", "money"] as const;
export type AppTab = (typeof APP_TABS)[number];

/** Tabs a member sees for an app: Money only with money.read. */
export function visibleTabs(canReadMoney: boolean): AppTab[] {
  return APP_TABS.filter((t) => t !== "money" || canReadMoney);
}

/** The tab to show for ?tab=...: an unknown or hidden tab falls back to Overview. */
export function pickTab(requested: string | null, visible: AppTab[]): AppTab {
  return requested && (visible as string[]).includes(requested) ? (requested as AppTab) : "overview";
}
