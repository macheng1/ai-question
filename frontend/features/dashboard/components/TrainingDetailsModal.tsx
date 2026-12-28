"use client";

import { useEffect, useState } from "react";
import { Banner, Button, Modal, Skeleton } from "@douyinfe/semi-ui";
import { getDashboard } from "../api";
import { reportFilters } from "../report";
import type { DashboardData, DashboardQuery } from "../types";
import { DashboardDetails } from "./DashboardDetails";

/** 沿用点击入口的筛选条件，弹窗内独立分页。 */
export function TrainingDetailsModal({ initialQuery, title, learnerLog, onClose }: {
  initialQuery: DashboardQuery;
  title: string;
  learnerLog?: boolean;
  onClose: () => void;
}) {
  const [query, setQuery] = useState(initialQuery);
  const [data, setData] = useState<DashboardData>();
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [retry, setRetry] = useState(0);

  useEffect(() => {
    let active = true;
    setLoading(true);
    setError("");
    getDashboard(query)
      .then((value) => { if (active) setData(value); })
      .catch((e) => {
        if (active) {
          setData(undefined);
          setError(e instanceof Error ? e.message : "明细加载失败");
        }
      })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [query, retry]);

  return (
    <Modal
      visible
      title={title}
      width="min(1200px, calc(100vw - 24px))"
      style={{ top: 24 }}
      bodyStyle={{ maxHeight: "calc(100vh - 180px)", overflowY: "auto" }}
      onCancel={onClose}
      footer={<Button onClick={onClose}>关闭</Button>}
    >
      {error ? (
        <div className="space-y-3">
          <Banner type="danger" description={error} closeIcon={null} />
          <Button onClick={() => setRetry((value) => value + 1)}>重试</Button>
        </div>
      ) : data ? (
        <DashboardDetails
          key={JSON.stringify([query.tab, query.status, reportFilters(query)])}
          inModal
          data={data}
          query={query}
          loading={loading}
          learnerLog={learnerLog}
          onChange={(value) => setQuery((previous) => ({ ...previous, ...value }))}
        />
      ) : <Skeleton active loading placeholder={<Skeleton.Paragraph rows={6} />} />}
    </Modal>
  );
}
