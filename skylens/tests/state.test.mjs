import { test } from "node:test";
import assert from "node:assert/strict";
import { seed, transition } from "../server/state.mjs";
test("submission is idempotent and review updates shared aircraft state", () => {
  let s = seed();
  const a = {
    type: "submit",
    taskId: "SL-2401",
    requestId: "one",
    note: "관찰 기록",
  };
  transition(s, a);
  transition(s, a);
  assert.equal(s.records.length, 1);
  assert.equal(s.revision, 1);
  transition(s, {
    type: "review",
    taskId: a.taskId,
    recordId: s.records[0].id,
    decision: "검토 완료",
  });
  assert.equal(s.tasks[0].progress, 100);
  assert.throws(() =>
    transition(s, {
      type: "review",
      taskId: a.taskId,
      recordId: s.records[0].id,
      decision: "검토 완료",
    }),
  );
});
test("revision request requires feedback and permits a corrected submission", () => {
  const s = seed();
  transition(s, {
    type: "submit",
    taskId: "SL-2401",
    note: "사진 관찰",
    requestId: "a",
  });
  assert.throws(() =>
    transition(s, {
      type: "review",
      taskId: "SL-2401",
      recordId: s.records[0].id,
      decision: "보완 요청",
    }),
  );
  transition(s, {
    type: "review",
    taskId: "SL-2401",
    recordId: s.records[0].id,
    decision: "보완 요청",
    feedback: "위치 추가",
  });
  transition(s, {
    type: "submit",
    taskId: "SL-2401",
    note: "좌측 날개",
    requestId: "b",
  });
  assert.equal(s.records.length, 2);
});
