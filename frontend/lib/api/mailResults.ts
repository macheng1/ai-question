export function matchesSelection(selected: number[], results: { employeeId: number }[]) {
  const expected = new Set(selected);
  return results.length === expected.size && results.every(row => expected.delete(row.employeeId));
}

export function splitDeliveryIssues<T extends { uncertain: boolean }>(issues: T[]) {
  const retry = issues.filter(issue => !issue.uncertain);
  return { retry, unknown: issues.length - retry.length };
}
