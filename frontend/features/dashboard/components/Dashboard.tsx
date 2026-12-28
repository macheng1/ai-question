"use client";
import { DashboardMetrics } from "./DashboardMetrics";
import { dateText } from "@/lib/dateTime";
import { useEffect, useMemo, useRef, useState } from "react";
import {
  Banner,
  Button,
  Card,
  DatePicker,
  Empty,
  Select,
  Skeleton,
  Space,
  Tabs,
  TabPane,
  Typography,
  Toast,
} from "@douyinfe/semi-ui";
import { IconRefresh } from "@douyinfe/semi-icons";
import { getDashboard, getDashboardOptions, exportDashboardReport } from "../api";
import type {
  DashboardData,
  DashboardFilters,
  DashboardOptions,
  DashboardQuery,
  DashboardStatus,
  DashboardRow,
} from "../types";
import { trainingCategories } from "@/features/trainings/api";
import { StudyHoursChart } from "./StudyHoursChart";
import { DashboardCharts } from "./DashboardCharts";
import { activePanel, dashboardTabs, panelTarget, tabForView, viewForScope, type DashboardView } from "../navigation";
import { reportFilters } from "../report";
import { DashboardDetails } from "./DashboardDetails";
import { TrainingDetailsModal } from "./TrainingDetailsModal";

const initialQuery: DashboardQuery = {
  tab: "trainings",
  status: "ALL",
  page: 1,
  pageSize: 10,
};
export function Dashboard() {
  const [options, setOptions] = useState<DashboardOptions>({
    learners: [],
    trainings: [],
    departments: [],
  });
  const [optionsError, setOptionsError] = useState("");
  const [draft, setDraft] = useState<DashboardFilters>({});
  const [view, setView] = useState<DashboardView>("overview");
  // 两个分页独立，只共享已点击查询的筛选条件。
  const [filters, setFilters] = useState<DashboardFilters>({});
  const [listQuery, setListQuery] = useState(initialQuery);
  const panel = activePanel(view);
  const query = useMemo(() => ({ ...filters, ...listQuery, tab: tabForView(view) }), [filters, listQuery, view]);
  const personal = query.employeeId != null;
  // 即使条件相同，查询和重置也要丢弃旧名单的勾选。翻页和调整每页条数沿用本次查询。
  const [queryVersion, setQueryVersion] = useState(0);
  const rosterKey = JSON.stringify([queryVersion, query.tab, query.status, reportFilters(query)]);
  const filterKey = JSON.stringify(reportFilters(query));
  const [result, setResult] = useState<{ key: string; filterKey: string; data: DashboardData }>();
  // 同一筛选范围切换卡片时只替换清单，保留概览与图表，避免布局跳动。
  const summary = result?.filterKey === filterKey ? result.data : undefined;
  const supportsPeople = summary?.overview.assignedPeople != null;
  // 切换页签到请求发起之间，不能把上一份清单当成新图表的数据。
  const data = result?.key === rosterKey ? result.data : undefined;
  const [learnerPage, setLearnerPage] = useState(1);
  const learnerPageSize = query.pageSize;
  const [learnerResult, setLearnerResult] = useState<{ key: string; data?: DashboardData; error?: string }>();
  const [error, setError] = useState("");
  const [fetching, setFetching] = useState(true);
  const loading = fetching || (!error && !!result && !data);
  const [refresh, setRefresh] = useState(0);
  const learnerKey = JSON.stringify([filterKey, learnerPage, learnerPageSize, refresh]);
  const learnerData = learnerResult?.key === learnerKey ? learnerResult.data : undefined;
  const learnerError = learnerResult?.key === learnerKey ? learnerResult.error : undefined;
  const [detailQuery, setDetailQuery] = useState<DashboardQuery>();
  const [detailLearner, setDetailLearner] = useState<string>();
  const [exporting, setExporting] = useState(false);
  const exportPending = useRef(false);
  async function downloadReport() {
    if (exportPending.current) return;
    exportPending.current = true;
    setExporting(true);
    try {
      await exportDashboardReport(query);
      Toast.success("PDF 报告已下载");
    } catch (error) {
      Toast.error(error instanceof Error ? error.message : "报告下载失败，请重试");
    } finally {
      exportPending.current = false;
      setExporting(false);
    }
  }
  useEffect(() => {
    let active = true;
    getDashboardOptions()
      .then((value) => {
        if (active) {
          setOptions(value);
          setOptionsError("");
        }
      })
      .catch((e) => {
        if (active)
          setOptionsError(e instanceof Error ? e.message : "筛选选项加载失败");
      });
    return () => {
      active = false;
    };
  }, [refresh]);
  useEffect(() => {
    let active = true;
    setFetching(true);
    setError("");
    getDashboard(query)
      .then((value) => {
        if (active) {
          // 分批发布时刷新可能命中旧实例。旧培训数据只用于学时图，不能把缺失的待完成人数显示为 0。
          if (query.tab === "trainings" && value.overview.assignedPeople == null) {
            setView(current => current === "trainings" ? "hours" : current);
          }
          setResult({ key: rosterKey, filterKey, data: value });
        }
      })
      .catch((e) => {
        if (active) {
          setError(e instanceof Error ? e.message : "数据加载失败");
          setResult(previous => previous?.filterKey === filterKey && previous.key !== rosterKey ? previous : undefined);
        }
      })
      .finally(() => {
        if (active) setFetching(false);
      });
    return () => {
      active = false;
    };
  }, [query, refresh, filterKey, rosterKey]);

  // 仅展开学时汇总时加载学员学时，未完成明细不再额外查询图表。
  useEffect(() => {
    if (view !== "hours") return;
    let active = true;
    getDashboard({
      ...initialQuery, ...filters, tab: "learnerHours", page: learnerPage, pageSize: learnerPageSize,
    })
      .then(value => {
        if (active) setLearnerResult({ key: learnerKey, data: value });
      })
      .catch((e) => {
        if (active) setLearnerResult({ key: learnerKey, error: e instanceof Error ? e.message : "学员统计加载失败" });
      });
    return () => { active = false; };
  }, [filters, view, learnerKey, learnerPage, learnerPageSize]);

  const change = (value: Partial<DashboardQuery>) => {
    if (value.tab === "learners") {
      setDetailQuery({ ...query, ...value, tab: "learners", page: 1 });
      return;
    }
    setListQuery((previous) => ({ ...previous, ...value }));
  };
  const selectView = (next: DashboardView) => {
    setLearnerPage(1);
    setView(next);
    setListQuery(previous => ({ ...initialQuery, pageSize: previous.pageSize }));
  };
  const overviewView = viewForScope("overview", personal, supportsPeople);
  const toggleHours = () => selectView(view === "hours" ? overviewView : "hours");
  const applyFilters = (next: DashboardFilters, reset = false) => {
    const nextView = viewForScope(view, next.employeeId != null, supportsPeople);
    // 单独搜索时始终列出该学员，不能沿用人员表里上一次选择的完成状态。
    const clearStatus = reset || nextView !== view || next.employeeId != null || personal;
    setLearnerPage(1);
    setQueryVersion(previous => previous + 1);
    setFilters({ ...next });
    setView(nextView);
    setListQuery({
      tab: tabForView(nextView),
      status: clearStatus ? "ALL" : query.status,
      page: 1,
      pageSize: query.pageSize,
    });
  };
  const training = (id: number, status: DashboardStatus = "ALL") => {
    setDetailQuery({ ...query, trainingId: id, tab: "learners", status, page: 1 });
  };
  const learnerLogs = (row: DashboardRow) => {
    if (row.employeeId == null) return;
    setDetailLearner(row.name);
    setDetailQuery({ ...query, employeeId: row.employeeId, tab: "learners", status: "ALL", page: 1 });
  };
  const status = (value: DashboardStatus) =>
    change({
      tab: "learners",
      status: value,
      page: 1,
    });
  const overview = summary?.overview;
  const learnerChart = learnerError ? (
    <Banner type="danger" description={learnerError} closeIcon={null}>
      <Button onClick={() => setRefresh(v => v + 1)}>重试</Button>
    </Banner>
  ) : !learnerData ? (
    <Skeleton loading placeholder={<Skeleton.Paragraph rows={6} />} />
  ) : (
    <StudyHoursChart totalHours={Math.max(overview?.studiedHours ?? 0, learnerData.overview.studiedHours)} data={learnerData} title="学员有效学时" tip="按学员统计，合计该学员在各场培训中看视频和阅读材料的有效时长。" onPageChange={setLearnerPage} />
  );
  const skeleton = <Skeleton loading placeholder={<Skeleton.Paragraph rows={6} />} />;
  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <Typography.Title heading={2} style={{ color: "#183f35", margin: 0 }}>
            概览
          </Typography.Title>
          <p className="mt-2 text-sm text-slate-500">企业培训与考核数据总览</p>
        </div>
        <Space wrap>
          <Button theme="solid" loading={exporting} disabled={loading || !data || !!error}
            title="按上方已查询条件导出概览报告，包含全部状态和全部页"
            onClick={downloadReport}>下载 PDF 报告</Button>
          <Typography.Text type="tertiary" size="small">
            {data
              ? `更新于 ${new Date(data.updatedAt).toLocaleTimeString("zh-CN", { hour12: false })}`
              : ""}
          </Typography.Text>
          <Button
            icon={<IconRefresh />}
            loading={loading}
            onClick={() => setRefresh((value) => value + 1)}
          >
            刷新
          </Button>
        </Space>
      </div>
      <Tabs
        activeKey={view === "logs" ? "logs" : "overview"}
        onChange={key => selectView(key === "logs" ? "logs" : overviewView)}
      >
        {dashboardTabs.map(tab => <TabPane key={tab.key} itemKey={tab.key} tab={tab.label} />)}
      </Tabs>
      <Card>
        <div className="grid items-end gap-4 sm:grid-cols-2 xl:grid-cols-3">
          <div className="min-w-0">
            <div className="mb-2 text-sm">预计入职时间</div>
            <DatePicker
              aria-label="预计入职时间"
              type="dateRange"
              format="yyyy-MM-dd"
              style={{ width: "100%" }}
              value={draft.effectiveStart && draft.effectiveEnd ? [
                new Date(`${draft.effectiveStart}T00:00:00`), new Date(`${draft.effectiveEnd}T00:00:00`),
              ] : undefined}
              onChange={value => {
                if (Array.isArray(value) && value[0] instanceof Date && value[1] instanceof Date)
                  setDraft(previous => ({ ...previous, effectiveStart: dateText(value[0] as Date), effectiveEnd: dateText(value[1] as Date) }));
                else setDraft(previous => ({ ...previous, effectiveStart: undefined, effectiveEnd: undefined }));
              }}
            />
          </div>
          <div className="min-w-0">
            <div className="mb-2 text-sm">培训时间</div>
            <DatePicker
              type="dateRange"
              format="yyyy-MM-dd"
              style={{ width: "100%" }}
              value={
                draft.start && draft.end
                  ? [
                      new Date(`${draft.start}T00:00:00`),
                      new Date(`${draft.end}T00:00:00`),
                    ]
                  : undefined
              }
              onChange={(value) => {
                if (
                  Array.isArray(value) &&
                  value[0] instanceof Date &&
                  value[1] instanceof Date
                )
                  setDraft((previous) => ({
                    ...previous,
                    start: dateText(value[0] as Date),
                    end: dateText(value[1] as Date),
                  }));
                else
                  setDraft((previous) => ({
                    ...previous,
                    start: undefined,
                    end: undefined,
                  }));
              }}
            />
          </div>
          <div className="min-w-0">
            <div className="mb-2 text-sm">培训名称</div>
            <Select
              aria-label="培训名称"
              style={{ width: "100%" }}
              filter
              showClear
              placeholder="全部培训"
              value={draft.trainingId}
              optionList={options.trainings.map((item) => ({
                value: item.id,
                label: item.name,
              }))}
              onChange={(value) =>
                setDraft((previous) => ({
                  ...previous,
                  trainingId: typeof value === "number" ? value : undefined,
                }))
              }
            />
          </div>
          <div className="min-w-0">
            <div className="mb-2 text-sm">部门</div>
            <Select
              aria-label="部门"
              style={{ width: "100%" }}
              filter
              showClear
              placeholder="全部部门"
              value={draft.departmentId}
              optionList={options.departments.map((item) => ({
                value: item.id,
                label: item.name,
              }))}
              onChange={(value) =>
                setDraft((previous) => ({
                  ...previous,
                  departmentId: typeof value === "number" ? value : undefined,
                }))
              }
            />
          </div>
          <div className="min-w-0">
            <div className="mb-2 text-sm">课程分类</div>
            <Select
              aria-label="课程分类"
              style={{ width: "100%" }}
              showClear
              placeholder="全部分类"
              value={draft.category}
              optionList={trainingCategories}
              onChange={(value) =>
                setDraft((previous) => ({
                  ...previous,
                  category: typeof value === "string" ? value : undefined,
                }))
              }
            />
          </div>
          <div className="min-w-0">
            <div className="mb-2 text-sm">学员</div>
            <Select aria-label="学员" style={{ width: "100%" }} filter showClear
              placeholder="输入姓名搜索学员" value={draft.employeeId}
              optionList={(options.learners ?? []).map((item) => ({
                value: item.id,
                label: [item.name, item.departmentName || "未分配部门", item.phone].filter(Boolean).join(" · "),
              }))}
              onChange={(value) => setDraft((previous) => ({ ...previous,
                employeeId: typeof value === "number" ? value : undefined,
              }))} />
          </div>
          <Space>
            <Button
              theme="solid"
              type="primary"
              loading={loading}
              onClick={() => applyFilters(draft)}
            >
              查询
            </Button>
            <Button
              disabled={loading}
              onClick={() => {
                setDraft({});
                applyFilters({}, true);
              }}
            >
              重置
            </Button>
          </Space>
        </div>
      </Card>
      {optionsError && (
        <Banner
          type="warning"
          description={`筛选选项加载失败：${optionsError}，请点击刷新重试。`}
        />
      )}
      {error && (
        <Banner
          type="danger"
          description={error}
          closeIcon={null}
          fullMode={false}
        >
          <Button onClick={() => setRefresh((value) => value + 1)}>重试</Button>
        </Banner>
      )}
      {summary && view !== "logs" ? (
        <>
          <DashboardMetrics overview={summary.overview} personal={personal} panel={view === "hours" ? "hours" : panel}
            onPanel={next => {
              const target = panelTarget(next, panel, summary.overview);
              if (target === "learners") status("ALL");
              else selectView(target);
            }}
            onCompleted={() => status("COMPLETED")}
            onHours={toggleHours} />
          {view === "hours" && data && (
            <div className="grid items-start gap-4 xl:grid-cols-2">
              <StudyHoursChart totalHours={Math.max(data.overview.studiedHours, learnerData?.overview.studiedHours ?? 0)} data={data} title="培训有效学时" tip="按培训统计，合计本场所有学员看视频和阅读材料的有效时间。" onPageChange={page => change({ page })} onTraining={training} />
              {learnerChart}
            </div>
          )}
          {panel && data && (
            <section className="min-w-0 space-y-4" aria-label="统计明细">
              {/* 翻页时若整份名单已清空，也要释放旧勾选。当前页为空时仍可保留其他页的选择。 */}
              <DashboardDetails key={`${rosterKey}:${refresh}:${data.total === 0}`} data={data} query={query} loading={loading}
                onChange={change} onTraining={training} onLearner={learnerLogs} />
            </section>
          )}
          {!data && !error && skeleton}
          <DashboardCharts data={summary} onStatus={status}
            onDepartment={departmentId => change({ departmentId, tab: "learners", status: "ALL", page: 1 })} />
        </>
      ) : data && view === "logs" ? (
        <DashboardDetails key={rosterKey + refresh} data={data} query={query} loading={loading}
          onChange={change} onTraining={training} />
      ) : !error && (loading ? skeleton : <Empty description="暂无数据" />)}
      {detailQuery && (
        <TrainingDetailsModal
          initialQuery={detailQuery}
          learnerLog={Boolean(detailLearner)}
          title={detailLearner ? `学习日志 · ${detailLearner}` : detailQuery.trainingId
            ? `培训明细 · ${options.trainings.find((item) => item.id === detailQuery.trainingId)?.name || "学员完成情况"}`
            : "学员完成情况"}
          onClose={() => { setDetailQuery(undefined); setDetailLearner(undefined); }}
        />
      )}
    </div>
  );
}
