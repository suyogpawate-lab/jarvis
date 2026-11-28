"""Central safety and consent policy for outbound JARVIS actions."""


SENSITIVE_ACTIONS = {
    "payment", "purchase", "delete", "account_change", "password_change",
    "security_change", "legal_commitment", "medical_decision",
}
LOW_RISK_AUTONOMOUS = {"reply", "react", "mark_read", "archive"}


class ActionPolicy:
    """Fail-closed policy; integrations must call evaluate before side effects."""

    def evaluate(self, *, action, explicit_request=False, opted_in=False,
                 relevant=False, sensitive=False, reversible=True):
        action = str(action or "").strip().lower()
        if not action:
            return {"allowed": False, "requires_approval": True, "reason": "Missing action."}
        if sensitive or action in SENSITIVE_ACTIONS or not reversible:
            return {"allowed": False, "requires_approval": True,
                    "reason": "Sensitive or irreversible actions require owner approval."}
        if explicit_request:
            return {"allowed": True, "requires_approval": False,
                    "reason": "The owner explicitly requested this action."}
        if opted_in and relevant and action in LOW_RISK_AUTONOMOUS:
            return {"allowed": True, "requires_approval": False,
                    "reason": "Relevant low-risk action is covered by an explicit opt-in."}
        return {"allowed": False, "requires_approval": True,
                "reason": "No matching explicit request or scoped autonomy permission."}
