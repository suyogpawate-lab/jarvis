import pytest

from integrations.background import BackgroundTaskQueue


def test_background_queue_persists_and_runs_api_job(tmp_path):
    path = tmp_path / "queue.db"
    queue = BackgroundTaskQueue(path, poll_interval=0.1)
    received = []
    queue.register("example", "sync", received.append)

    job_id = queue.enqueue("example", "sync", {"cursor": "abc"})
    assert queue.run_once() is True
    assert received == [{"cursor": "abc"}]
    assert queue.status(job_id)["status"] == "done"

    # A new queue instance sees the same durable job state.
    reopened = BackgroundTaskQueue(path)
    assert reopened.status(job_id)["status"] == "done"


def test_unknown_operation_fails_closed_and_is_retryable(tmp_path):
    queue = BackgroundTaskQueue(tmp_path / "queue.db", max_attempts=2)
    job_id = queue.enqueue("unknown", "send", {"text": "hello"})

    assert queue.run_once() is True
    state = queue.status(job_id)
    assert state["status"] == "retry"
    assert state["attempts"] == 1
    assert "No handler registered" in state["last_error"]


def test_queue_rejects_missing_provider_or_operation(tmp_path):
    queue = BackgroundTaskQueue(tmp_path / "queue.db")
    with pytest.raises(ValueError):
        queue.enqueue("", "sync", {})
    with pytest.raises(ValueError):
        queue.enqueue("example", "", {})
