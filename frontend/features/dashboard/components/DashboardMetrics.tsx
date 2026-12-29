import styles from "./DashboardMetrics.module.css";
import { Card } from "@douyinfe/semi-ui";
import {
  IconCalendar, IconUserGroup, IconHourglass, IconClear,
  IconTickCircle, IconCheckList, IconClock,
} from "@douyinfe/semi-icons";
import { formatStudyDuration } from "@/lib/duration";
import type { DashboardData } from "../types";
import { detailTitles, metricCounts, type DashboardPanel } from "../navigation";
import { StatHint } from "./StatHint";

export function DashboardMetrics({ overview, personal, panel, onPanel, onCompleted, onHours }: {
  overview: DashboardData["overview"];
  personal: boolean;
  panel?: DashboardPanel | "hours";
  onPanel: (next: DashboardPanel) => void;
  onCompleted: () => void;
  onHours: () => void;
}) {
  const counts = metricCounts(overview, personal);
  const { byPerson, unit } = counts;
  const legacyPersonal = personal && !byPerson;
  const rateUnit = personal ? "场" : "人次";
  const cards = [
    {
      key: "trainings",
      label: detailTitles.trainings, icon: <IconCalendar />,
      value: overview.trainingCount, unit: "场", detail: "当前筛选范围",
      tip: "每场培训计 1 场。按开始日期筛选，未设开始日期时按创建日期。",
      action: () => onPanel("trainings"),
    },
    {
      key: "people",
      label: legacyPersonal ? "应完成课程数" : byPerson ? "应完成人数" : "应完成人次", icon: <IconUserGroup />,
      value: counts.assigned, unit,
      detail: legacyPersonal ? `已完成 ${overview.completed} 场` : byPerson ? `全部完成 ${overview.completedPeople} 人` : "每人每场计一次",
      tip: legacyPersonal ? "按当前筛选范围内分配给该学员的培训场次统计。"
        : !byPerson ? "每位学员每场培训计 1 人次。" : "统计当前范围内分配了培训的学员，每人只计一次。全部应参加的培训都完成，才算该学员已完成。",
      action: () => onPanel("people"),
    },
    {
      key: "pendingPeople",
      label: legacyPersonal ? "待完成课程数" : byPerson ? "待完成人数" : "待完成人次", icon: <IconHourglass />, accent: "#b45309",
      value: counts.pending, unit,
      detail: `未开始 ${counts.notStarted} / 进行中 ${counts.inProgress}`,
      tip: !byPerson ? "未开始和进行中的培训均计入，含逾期。" : "至少有一场未完成的学员，含逾期。所有培训均未开始算未开始，其余待完成学员算进行中。",
      action: () => onPanel("pendingPeople"),
    },
    {
      key: "failedExams",
      label: legacyPersonal ? "考试未通过场次" : byPerson ? "考试未通过人数" : "考试未通过人次", icon: <IconClear />, accent: "#cf2529",
      value: counts.failed, unit,
      detail: byPerson ? "已用完考试次数仍未通过" : "最近一次考试未通过",
      tip: byPerson
        ? "每场培训按设置的考试次数上限（含首次）判断。次数已用完且最后一次已判分、未通过才计入。同一学员只计 1 人。"
        : "每场考试按最后一次作答判断，已判分且未通过才计入。未考、答题中和待批阅不计入。",
      action: () => onPanel("failedExams"),
    },
    {
      key: "completionRate",
      label: "培训完成率", icon: <IconTickCircle />,
      value: overview.completionRate == null ? "—" : `${overview.completionRate}%`,
      detail: `已完成 ${overview.completed} / 应完成 ${overview.assigned} ${rateUnit}`,
      tip: personal ? "已完成场次 ÷ 应完成场次。" : "已完成人次 ÷ 应完成人次。学完材料且已提交关联考试答卷即完成。无考试时只看学习。",
      action: onCompleted,
    },
    {
      key: "passRate",
      label: "考试通过率", icon: <IconCheckList />,
      value: overview.passRate == null ? "—" : `${overview.passRate}%`,
      detail: `通过 ${overview.passed} / 应考 ${overview.examAssigned} ${rateUnit}`,
      tip: personal ? "通过场次 ÷ 应考场次。每场取最近一次考试记录。" : "通过人次 ÷ 应考人次。按最近一次考试记录判断，未考和待批阅也计入应考人次。",
    },
    {
      key: "hours",
      label: "有效学习时长", icon: <IconClock />,
      value: formatStudyDuration(overview.studiedHours), detail: "累计有效学时",
      tip: "当前范围内看视频和阅读材料的有效时长之和。点击查看培训和学员的有效学时图表。",
      action: onHours,
    },
  ];
  return (
    <div className={styles.container}><div className={styles.cards}>
      {cards.map(card => {
        const active = card.key === panel;
        const color = card.accent ?? "#183f35";
        return (
          <Card key={card.key} className="relative min-w-0" bodyStyle={{ padding: "14px 11px" }}
            style={active ? { backgroundColor: "#eef7ff", borderColor: "#4096ff" }
              : card.key === "failedExams" ? { backgroundColor: "#fff5f5", borderColor: "#ffd0ce" } : undefined}>
            <div className={`${styles.label} mb-2 flex flex-wrap items-center gap-x-1 text-sm`}>
              <span style={{ color: card.accent ?? "#28856c" }}>{card.icon}</span>
              {card.label}
              <span className="relative z-[1] inline-flex"><StatHint label={card.label} text={card.tip} /></span>
            </div>
            <div className="py-1 text-xl font-semibold tabular-nums 2xl:text-2xl" style={{ color }}>
              {card.action && <button type="button" className="absolute inset-0 rounded-md hover:bg-sky-500/5 focus-visible:outline-blue-600"
                aria-label={`${active ? "收起" : "查看"}${card.label}明细`}
                aria-expanded={card.key === "completionRate" ? undefined : active}
                onClick={card.action} />}
              <span className={String(card.value).length > 7 ? "break-words text-lg" : ""}>{card.value}</span>
              {card.unit && <span className="ml-1 text-xs">{card.unit}</span>}
            </div>
            <p className="mt-2 text-xs leading-5 text-slate-500">{card.detail}</p>
          </Card>
        );
      })}
    </div></div>
  );
}
