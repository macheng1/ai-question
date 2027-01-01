"""Generate INSERTs from one employee deletion archive exported as JSON lines."""
import json
import re
import sys
import uuid
from decimal import Decimal

# Parents first; shared departments, trainings, exams and questions must still exist.
TABLES = (
    "organization_employee", "organization_external_identity", "training_scope_target",
    "assessment_scope_target", "training_audience", "assessment_roster", "learner_paper_binding",
    "candidate_learning_session", "candidate_video_progress", "candidate_material_progress",
    "training_recovery_credit", "training_video_exemption", "assessment_participant", "assessment_attempt",
    "assessment_attempt_question", "assessment_answer", "assessment_candidate_guard",
    "learning_clock", "training_survey_response", "training_reminder_delivery",
)


def literal(value):
    if value is None:
        return "NULL"
    if isinstance(value, bool):
        return "1" if value else "0"
    if isinstance(value, (int, Decimal)):
        return str(value)
    if isinstance(value, str):
        # Boundaries remain unambiguous even with quotes, backslashes or newlines.
        return "CONVERT(X'" + value.encode("utf-8").hex() + "' USING utf8mb4)"
    raise ValueError("Unexpected database column type")


def generate(lines, output):
    batches = {table: [] for table in TABLES}
    operation = None
    for line in lines:
        record = json.loads(line, parse_float=Decimal)
        current = uuid.UUID(record["operation"])
        if operation is not None and operation != current:
            raise ValueError("Export exactly one maintenance operation")
        operation = current
        batches[record["table"]].extend(record["rows"])
    if not batches["organization_employee"]:
        raise ValueError("Archive contains no employee records")

    print("SET SESSION time_zone = '+00:00';\nSTART TRANSACTION;", file=output)
    for table, rows in batches.items():
        for row in rows:
            if not row or not all(re.fullmatch(r"[a-zA-Z_][a-zA-Z0-9_]*", key) for key in row):
                raise ValueError("Invalid database column")
            columns = ", ".join(f"`{column}`" for column in row)
            values = ", ".join(literal(value) for value in row.values())
            print(f"INSERT INTO `{table}` ({columns}) VALUES ({values});", file=output)
    print("COMMIT;", file=output)


if __name__ == "__main__":
    generate(sys.stdin, sys.stdout)
