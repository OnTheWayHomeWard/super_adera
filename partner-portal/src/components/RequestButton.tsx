import { EditOutlined } from "@ant-design/icons";
import { Button } from "antd";
import { useNavigate } from "react-router";
import { useMe } from "../auth/MeContext";
import { s } from "../i18n";
import { can, isSuspended } from "../lib/abilities";
import { newRequestLink } from "../lib/requests";
import type { RequestType } from "../lib/types";

/** "Request a change" for one app and type; hidden when the member's role cannot ask for changes. */
export function RequestButton({ appId, type, extra, text = s.apps.requestChange, size = "middle", primary }: { appId: string; type: RequestType; extra?: Record<string, string>; text?: string; size?: "small" | "middle"; primary?: boolean }) {
  const { me } = useMe();
  const navigate = useNavigate();
  if (!can(me, appId, "requests.write") || isSuspended(me)) return null;
  return (
    <Button size={size} type={primary ? "primary" : "default"} icon={<EditOutlined />} onClick={() => navigate(newRequestLink(appId, type, extra))}>
      {text}
    </Button>
  );
}
