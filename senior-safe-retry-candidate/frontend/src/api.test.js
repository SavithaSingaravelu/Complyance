import { afterEach, describe, expect, it, vi } from 'vitest'
import { fetchTasks } from './api.js'

describe('provided task-list API adapter', () => {
  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('normalizes the published backend task shape for the supplied UI shell', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(
      new Response(JSON.stringify({
        tasks: [{
          id: 'task-alpha-retryable',
          workflowId: 'workflow-alpha',
          title: 'Submit invoice to gateway',
          status: 'FAILED_RETRYABLE',
          version: 0
        }]
      }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' }
      })
    ))

    await expect(fetchTasks('tenant-alpha-token')).resolves.toEqual([{
      taskId: 'task-alpha-retryable',
      workflowId: 'workflow-alpha',
      name: 'Submit invoice to gateway',
      state: 'FAILED_RETRYABLE',
      version: 0,
      attemptCount: 0
    }])
  })
})

import {
  describe,
  expect,
  it,
  vi,
  beforeEach,
} from "vitest";

import {
  retryTask,
} from "./api";

describe("retryTask", () => {

  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it("sends expected version and idempotency key", async () => {

    global.fetch = vi.fn()
        .mockResolvedValue({
          ok: true,
          status: 202,
          json: async () => ({
            id: "task-1",
            status: "RETRY_QUEUED",
            version: 1,
          }),
        });

    await retryTask(
        "workflow-1",
        "task-1",
        0
    );

    expect(fetch).toHaveBeenCalledTimes(1);

    const [
      url,
      options,
    ] = fetch.mock.calls[0];

    expect(url)
        .toBe(
            "/api/workflows/workflow-1/tasks/task-1/retry"
        );

    expect(options.method)
        .toBe("POST");

    expect(
        options.headers["Idempotency-Key"]
    ).toMatch(/^retry-/);

    expect(
        JSON.parse(options.body)
    ).toEqual({
      expectedVersion: 0,
    });
  });

  it("returns 202 response", async () => {

    global.fetch = vi.fn()
        .mockResolvedValue({
          ok: true,
          status: 202,
          json: async () => ({
            id: "task-1",
            status: "RETRY_QUEUED",
            version: 1,
          }),
        });

    const result =
        await retryTask(
            "workflow-1",
            "task-1",
            0
        );

    expect(result.status)
        .toBe(202);

    expect(result.data.status)
        .toBe("RETRY_QUEUED");
  });

  it("exposes 409 conflict", async () => {

    global.fetch = vi.fn()
        .mockResolvedValue({
          ok: false,
          status: 409,
          json: async () => ({
            code: "STALE_TASK_VERSION",
            message:
                "Expected version 0 but current version is 1",
          }),
        });

    await expect(
        retryTask(
            "workflow-1",
            "task-1",
            0
        )
    ).rejects.toMatchObject({
      status: 409,
      code: "STALE_TASK_VERSION",
    });
  });
});
