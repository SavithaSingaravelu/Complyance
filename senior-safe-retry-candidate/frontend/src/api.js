export class ApiError extends Error {
  constructor(message, status) {
    super(message)
    this.name = 'ApiError'
    this.status = status
  }
}
const API_BASE = "/api";

export async function fetchTasks() {
  const response = await fetch(`${API_BASE}/tasks`, {
    headers: {
      Authorization: "Bearer demo-token",
    },
  });

  if (!response.ok) {
    throw await parseApiError(response);
  }

  return response.json();
}

export async function retryTask(
    workflowId,
    taskId,
    expectedVersion
) {
  const idempotencyKey =
      `retry-${crypto.randomUUID()}`;

  const response = await fetch(
      `${API_BASE}/workflows/${workflowId}/tasks/${taskId}/retry`,
      {
        method: "POST",
        headers: {
          Authorization: "Bearer demo-token",
          "Content-Type": "application/json",
          "Idempotency-Key": idempotencyKey,
        },
        body: JSON.stringify({
          expectedVersion,
        }),
      }
  );

  if (!response.ok) {
    throw await parseApiError(response);
  }

  return {
    data: await response.json(),
    status: response.status,
    idempotencyKey,
  };
}

async function parseApiError(response) {
  let body;

  try {
    body = await response.json();
  } catch {
    body = {};
  }

  const error = new Error(
      body.message ||
      `Request failed with status ${response.status}`
  );

  error.status = response.status;
  error.code = body.code;

  return error;
}

function normalizeTask(task) {
  return {
    taskId: task.taskId ?? task.id,
    workflowId: task.workflowId,
    name: task.name ?? task.title,
    state: task.state ?? task.status,
    version: Number(task.version ?? 0),
    attemptCount: Number(task.attemptCount ?? 0),
    ...(task.lastError ? { lastError: task.lastError } : {})
  }
}

export async function fetchTasks(authToken) {
  const response = await fetch('/api/tasks', {
    method: 'GET',
    headers: {
      Accept: 'application/json',
      Authorization: `Bearer ${authToken}`
    }
  })
  const payload = await response.json()

  if (!response.ok) {
    throw new ApiError(payload.message ?? 'The task list could not be loaded.', response.status)
  }

  return Array.isArray(payload.tasks) ? payload.tasks.map(normalizeTask) : []
}

export async function requestRetry(_request) {
  // TODO(candidate): implement the published retry endpoint contract here.
  // The backend, not this browser client, remains authoritative for tenant identity.
  throw new Error('Retry API integration has not been implemented yet.')
}
