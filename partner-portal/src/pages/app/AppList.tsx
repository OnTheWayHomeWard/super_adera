import { PageHeader } from "../../components/common";
import { s } from "../../i18n";
import { AppsCard } from "../Home";

export function AppListPage() {
  return (
    <>
      <PageHeader title={s.apps.title} />
      <AppsCard />
    </>
  );
}
