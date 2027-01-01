import Link from "next/link";
import { H5Shell } from "./H5Shell";

export function ExpiredTrainingExamEntry() {
  return <H5Shell title="培训考试" backHref="/learner">
    <div className="h5-empty">
      <p>此培训考试入口已失效，请从当前培训重新进入。</p>
      <Link className="mt-3 text-blue-700 underline" href="/learner">返回学员中心</Link>
    </div>
  </H5Shell>;
}
