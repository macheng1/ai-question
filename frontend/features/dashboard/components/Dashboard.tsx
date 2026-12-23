"use client";
import { StatHint } from "./StatHint";
import { formatStudyDuration } from "@/lib/duration";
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
import {
  IconCalendar,
  IconUserGroup,
  IconTickCircle,
  IconClock,
  IconCheckList,
  IconHourglass,
  IconClear,
  IconRefresh,
} from "@douyinfe/semi-icons";
import { getDashboard, getDashboardOptions, exportDashboardReport } from "../api";
import type {
  DashboardData,
  DashboardFilters,
  DashboardOptions,
  DashboardQuery,
  DashboardStatus,
} from "../types";
import { trainingCategories } from "@/features/trainings/api";
import { LearnerCompletionChart } from "./LearnerCompletionChart";
import { StudyHoursChart } from "./StudyHoursChart";
import { DashboardCharts } from "./DashboardCharts";
import { dashboardTabs, type DashboardView } from "../navigation";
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
  const query = useMemo(() => ({ ...filters, ...listQuery }), [filters, listQuery]);
  // 翻页时保留清单勾选，切换筛选范围时重新挂载。
  const rosterKey = JSON.stringify([query.tab, query.status, reportFilters(query)]);
  const [result, setResult] = useState<{ key: string; data: DashboardData }>();
  // 切换页签到请求发起之间，不能把上一份清单当成新图表的数据。
  const data = result?.key === rosterKey ? result.data : undefined;
  const [learnerResult, setLearnerResult] = useState<{ key: string; data: DashboardData }>();
  const learnerData = learnerResult?.key === rosterKey ? learnerResult.data : undefined;
  const [learnerPage, setLearnerPage] = useState(1);
  const learnerPageSize = view === "incomplete" ? initialQuery.pageSize : query.pageSize;
  const [learnerError, setLearnerError] = useState("");
  const [learnerLoading, setLearnerLoading] = useState(false);
  const [error, setError] = useState("");
  const [fetching, setFetching] = useState(true);
  const loading = fetching || (!!result && !data);
  const [refresh, setRefresh] = useState(0);
  const [detailQuery, setDetailQuery] = useState<DashboardQuery>();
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
          setResult({ key: rosterKey, data: value });
        }
      })
      .catch((e) => {
        if (active) {
          setError(e instanceof Error ? e.message : "数据加载失败");
          setResult(undefined);
        }
      })
      .finally(() => {
        if (active) setFetching(false);
      });
    return () => {
      active = false;
    };
  }, [query, refresh, view, rosterKey]);

  // 完成情况按筛选范围内的全部培训汇总，未完成明细本身不含已完成的培训。
  useEffect(() => {
    if (view !== "trainings" && view !== "incomplete") return;
    let active = true;
    setLearnerLoading(true);
    setLearnerError("");
    getDashboard({
      ...initialQuery, ...filters, tab: "learnerHours", pageSize: learnerPageSize,
      ...(view === "incomplete" ? { completionPage: learnerPage } : { page: learnerPage }),
    })
      .then(value => {
        if (active) setLearnerResult({ key: rosterKey, data: value });
      })
      .catch((e) => {
        if (active) {
          setLearnerResult(undefined);
          setLearnerError(e instanceof Error ? e.message : "学员统计加载失败");
        }
      })
      .finally(() => {
        if (active) setLearnerLoading(false);
      });
    return () => { active = false; };
  }, [filters, refresh, view, rosterKey, learnerPage, learnerPageSize]);

  const change = (value: Partial<DashboardQuery>) => {
    if (value.tab === "learners") {
      setDetailQuery({ ...query, ...value, tab: "learners", page: 1 });
      return;
    }
    if (value.tab) setView(value.tab);
    setListQuery((previous) => ({ ...previous, ...value }));
  };
  const selectView = (key: string) => {
    const next = dashboardTabs.find((tab) => tab.key === key)?.key;
    if (!next) return;
    setLearnerPage(1);
    setView(next);
    setListQuery((previous) => ({
      ...previous,
      tab: next === "overview" ? "trainings" : next,
      status: "ALL",
      page: 1,
    }));
  };
  const training = (id: number) => {
    setDetailQuery({ ...query, trainingId: id, tab: "learners", status: "ALL", page: 1 });
  };
  const status = (value: DashboardStatus) =>
    change({
      tab: "learners",
      status: value,
      page: 1,
    });
  const overview = data?.overview;
  const learnerChart = learnerError ? (
    <Banner type="danger" description={learnerError} closeIcon={null}>
      <Button onClick={() => setRefresh(v => v + 1)}>重试</Button>
    </Banner>
  ) : !learnerData ? (
    <Skeleton loading placeholder={<Skeleton.Paragraph rows={6} />} />
  ) : view === "incomplete" ? (
    learnerData.completion && (
      <div className="aria-busy:opacity-60" aria-busy={learnerLoading} inert={learnerLoading}>
        <LearnerCompletionChart key={learnerData.completion.page} data={learnerData.completion} onPageChange={setLearnerPage} />
      </div>
    )
  ) : (
    <StudyHoursChart totalHours={Math.max(overview?.studiedHours ?? 0, learnerData.overview.studiedHours)} data={learnerData} title="学员有效学时" tip="按学员统计，合计该学员在各场培训中看视频和阅读材料的有效时长。" onPageChange={setLearnerPage} />
  );
  const learner = options.learners?.find((item) => item.id === query.employeeId);
  const personal = query.employeeId != null;
  const metrics = overview
    ? [
        {
          label: "培训数量",
          tip: "每场培训计 1 场。按开始日期筛选，未设开始日期时按创建日期。",
          value: String(overview.trainingCount),
          unit: "场",
          detail: "当前筛选范围",
          icon: <IconCalendar />,
          action: () => change({ tab: "trainings", status: "ALL", page: 1 }),
        },
        {
          label: "应完成人次",
          tip: "按培训名单统计，每位学员每场计 1 人次。",
          value: String(overview.assigned),
          unit: "人次",
          detail: "员工 × 培训名单",
          icon: <IconUserGroup />,
          action: () => status("ALL"),
        },
        {
          label: "培训完成率",
          tip: "已完成人次 ÷ 应完成人次。学完材料且已提交关联考试答卷，才算完成。无考试时只看学习。",
          value:
            overview.completionRate == null
              ? "—"
              : `${overview.completionRate}%`,
          unit: "",
          detail: `已完成 ${overview.completed} / 应完成 ${overview.assigned}`,
          icon: <IconTickCircle />,
          action: () => status("COMPLETED"),
        },
        {
          label: "有效学习时长",
          tip: "所有学员看视频和阅读材料的有效时长之和，按时、分、秒显示。",
          value: formatStudyDuration(overview.studiedHours),
          unit: "",
          detail: "累计有效学时",
          icon: <IconClock />,
          action: () => change({ tab: "logs", status: "ALL", page: 1 }),
        },
        {
          label: "考试通过率",
          tip: "通过人次 ÷ 应考人次。按最近一次考试记录判断，未考和待批阅也计入应考人次。",
          value: overview.passRate == null ? "—" : `${overview.passRate}%`,
          unit: "",
          detail: `通过 ${overview.passed} / 应考 ${overview.examAssigned}`,
          icon: <IconCheckList />,
        },
        {
          label: personal ? "待完成课程数" : "待完成人次",
          tip: "未开始和进行中的培训都计入待完成，含已逾期的培训。点击数字查看名单。",
          value: String(overview.assigned - overview.completed),
          unit: personal ? "场" : "人次",
          detail: `未开始 ${overview.notStarted} / 进行中 ${overview.inProgress}`,
          icon: <IconHourglass />,
          action: () => selectView("incomplete"),
          accent: "#d97706",
        },
        {
          label: personal ? "考试未通过场次" : "考试未通过人次",
          tip: "按每位学员每场培训最近一次考试记录统计。仅计已出成绩且未通过的记录，未考试、考试中和待批阅不计入。点击数字查看清单。",
          value: overview.failedExams == null ? "—" : String(overview.failedExams),
          unit: personal ? "场" : "人次",
          detail: "最近一次考试未通过",
          icon: <IconClear />,
          action: () => selectView("failedExams"),
          accent: "#cf2529",
          highlight: true,
        },
      ]
    : [];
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
      <div className="overflow-x-auto">
        <Tabs style={{ minWidth: 680 }} activeKey={view} onChange={selectView}>
          {dashboardTabs.filter((tab) => tab.key !== "learners").map((tab) => (
            <TabPane key={tab.key} itemKey={tab.key} tab={tab.label} />
          ))}
        </Tabs>
      </div>
      <Card>
        <div className="grid items-end gap-4 sm:grid-cols-2 xl:grid-cols-3">
          <div className="min-w-0">
            <div className="mb-2 text-sm">邀请学员培训时间</div>
            <DatePicker
              aria-label="邀请学员培训时间"
              type="dateRange"
              format="yyyy-MM-dd"
              style={{ width: "100%" }}
              value={draft.inviteStart && draft.inviteEnd ? [
                new Date(`${draft.inviteStart}T00:00:00`), new Date(`${draft.inviteEnd}T00:00:00`),
              ] : undefined}
              onChange={value => {
                if (Array.isArray(value) && value[0] instanceof Date && value[1] instanceof Date)
                  setDraft(previous => ({ ...previous, inviteStart: dateText(value[0] as Date), inviteEnd: dateText(value[1] as Date) }));
                else setDraft(previous => ({ ...previous, inviteStart: undefined, inviteEnd: undefined }));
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
              onClick={() => {
                setLearnerPage(1);
                setFilters({ ...draft });
                setListQuery({
                  tab: query.tab,
                  status: query.status,
                  page: 1,
                  pageSize: query.pageSize,
                });
              }}
            >
              查询
            </Button>
            <Button
              disabled={loading}
              onClick={() => {
                setDraft({});
                setLearnerPage(1);
                setFilters({});
                setListQuery({
                  ...initialQuery,
                  tab: query.tab,
                  pageSize: query.pageSize,
                });
              }}
            >
              重置
            </Button>
          </Space>
        </div>
      </Card>
      {learner && <Card>
        <div className="flex flex-wrap items-center gap-x-8 gap-y-2">
          <strong>{learner.name} · 个人培训概览</strong>
          <span>当前部门：{learner.departmentName || "未分配部门"}</span>
          {learner.phone && <span>手机号：{learner.phone}</span>}
          {!loading && !error && overview && <span>学习中 {overview.inProgress} 场 · 未开始 {overview.notStarted} 场 · 已完成 {overview.completed} 场</span>}
        </div>
        <p className="mt-2 text-sm text-slate-500">下方数据按当前筛选条件统计；部门筛选和历史培训统计采用分配时的部门。</p>
      </Card>}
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
      {loading && !((view === "incomplete" || view === "failedExams") && data) ? (
        <Skeleton
          loading
          placeholder={
            <div className="space-y-5">
              <Skeleton.Paragraph rows={3} />
              <Skeleton.Paragraph rows={8} />
            </div>
          }
        />
      ) : data ? (
        <>
          {view === "overview" ? (
            <>
              <div className="grid grid-cols-2 gap-3 md:grid-cols-3 xl:grid-cols-4 2xl:grid-cols-7">
                {metrics.map((metric) => (
                  <Card
                    key={metric.label}
                    className="min-w-0"
                    bodyStyle={{ padding: 14 }}
                    style={metric.highlight ? { backgroundColor: "#fff5f5", borderColor: "#ffd0ce" } : undefined}
                  >
                    <div className="mb-2 flex items-center gap-2 text-sm">
                      <span
                        style={{
                          color: metric.accent ?? "#28856c",
                        }}
                      >
                        {metric.icon}
                      </span>
                      {metric.label}
                      <StatHint label={metric.label} text={metric.tip} />
                    </div>
                    {metric.action ? (
                      <Button
                        theme="borderless"
                        aria-label={`查看${metric.label}明细`}
                        onClick={metric.action}
                        style={{
                          color: metric.accent ?? "#183f35",
                          height: "auto",
                          padding: "4px 0",
                          maxWidth: "100%",
                        }}
                      >
                        <span className={`font-semibold ${metric.value.length > 7 ? "whitespace-normal break-words text-left text-lg leading-6" : "text-2xl"}`}>
                          {metric.value}
                        </span>
                        <span className="ml-1 text-xs">{metric.unit}</span>
                      </Button>
                    ) : (
                      <div className="py-1 text-2xl font-semibold text-[#183f35]">{metric.value}</div>
                    )}
                    <p className="mt-2 text-xs text-slate-500">
                      {metric.detail}
                    </p>
                  </Card>
                ))}
              </div>
              <DashboardCharts
                data={data}
                onStatus={status}
                onDepartment={(id) => {
                  change({
                    departmentId: id,
                    tab: "learners",
                    status: "ALL",
                    page: 1,
                  });
                }}
              />
            </>
          ) : view === "trainings" ? (
            <div className="grid items-start gap-4 xl:grid-cols-2">
              <StudyHoursChart totalHours={Math.max(data.overview.studiedHours, learnerData?.overview.studiedHours ?? 0)} data={data} title="培训有效学时" tip="按培训统计，合计本场所有学员看视频和阅读材料的有效时长。" onPageChange={page => change({ page })} onTraining={training} />
              {learnerChart}
            </div>
          ) : (
            <>
              <DashboardDetails key={rosterKey} data={data} query={query} loading={loading} onChange={change} onTraining={training} />
              {view === "incomplete" && learnerChart}
            </>
          )}
        </>
      ) : !error ? (
        <Empty description="暂无数据" />
      ) : null}
      {detailQuery && (
        <TrainingDetailsModal
          initialQuery={detailQuery}
          title={detailQuery.trainingId
            ? `培训明细 · ${options.trainings.find((item) => item.id === detailQuery.trainingId)?.name || "学员完成情况"}`
            : "学员完成情况"}
          onClose={() => setDetailQuery(undefined)}
        />
      )}
    </div>
  );
}
