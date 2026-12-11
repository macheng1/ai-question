const learningEndpoint = /^\/public\/(?:courses|exams)\/\d+\/learning(?:\/|$)/;
const completionEndpoint = /^\/public\/courses\/\d+\/complete$/;
let redirecting = false;

// The same learner can open a QR link and the personal center in separate tabs.
export function learningLoginPath(pathname: string, search: string) {
  const query = new URLSearchParams(search);
  const course = /^\/training\/(\d+)\/?$/.exec(pathname);
  if (course) {
    if (query.get("fromLearner") !== "0" && ["resume", "exam", "review"].some(mode => query.get(mode) === "1")) return "/learner-login";
    return `/training/${course[1]}`;
  }

  const exam = /^\/kaoshi\/(\d+)(?:\/learning)?\/?$/.exec(pathname);
  if (exam && query.get("fromLearner") !== "1") {
    const params = new URLSearchParams({ reauth: "1" });
    const trainingId = query.get("trainingId");
    if (trainingId && /^\d+$/.test(trainingId)) params.set("trainingId", trainingId);
    return `/kaoshi/${exam[1]}?${params}`;
  }
  return "/learner-login";
}

export function handleLearningUnauthorized(path: string, requestAuthorization: string) {
  if (typeof window === "undefined" || redirecting) return;
  if (!learningEndpoint.test(path) && !completionEndpoint.test(path) && !/^\/learner\/trainings\/\d+\/review(?:\/|$)/.test(path)) return;
  if (!/^\/(training|kaoshi|learner)(?:\/|$)/.test(window.location.pathname)) return;
  // A response from a previous login can arrive after credentials have changed.
  const current = window.localStorage.getItem("aiquestion_learner_access_token");
  if (requestAuthorization.trim() !== (current ? `Bearer ${current}` : "")) return;
  redirecting = true;
  window.location.replace(learningLoginPath(window.location.pathname, window.location.search));
}
