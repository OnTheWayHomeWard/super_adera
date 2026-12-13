import type { Session } from "./types";

/** The device text of a session: the browser/user agent and IP of its first device. */
export function sessionDevice(sn: Session): { userAgent: string; ip: string } {
  const d = sn.devices?.[0];
  return { userAgent: sn.userAgent ?? d?.userAgent ?? "-", ip: sn.ipAddress ?? d?.ipAddress ?? "-" };
}

/** Is this the session of this browser? The server's flag wins; else compare with Kratos' whoami id. */
export function isCurrent(sn: Session, currentId: string | undefined): boolean {
  if (typeof sn.current === "boolean") return sn.current;
  return Boolean(currentId) && sn.id === currentId;
}

/** A short browser name from a user agent ("Chrome on Windows"). */
export function shortAgent(ua: string): string {
  if (!ua || ua === "-") return "-";
  const browser = /Edg\//.test(ua) ? "Edge" : /Firefox\//.test(ua) ? "Firefox" : /Chrome\//.test(ua) ? "Chrome" : /Safari\//.test(ua) ? "Safari" : null;
  const os = /Windows/.test(ua) ? "Windows" : /Android/.test(ua) ? "Android" : /iPhone|iPad/.test(ua) ? "iOS" : /Mac OS X/.test(ua) ? "macOS" : /Linux/.test(ua) ? "Linux" : null;
  if (browser && os) return `${browser} on ${os}`;
  return browser ?? os ?? ua.slice(0, 60);
}
