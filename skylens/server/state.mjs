export const seed = () => ({
  revision: 0,
  tasks: [
    {
      id: "SL-2401",
      aircraft: "HL8201",
      model: "A321neo",
      zone: "좌측 날개 · 외관",
      title: "출항 전 외관 점검",
      assignee: "김지훈",
      status: "진행 중",
      progress: 40,
    },
    {
      id: "SL-2402",
      aircraft: "HL8305",
      model: "B787-9",
      zone: "동체 · 패널",
      title: "동체 패널 육안 점검",
      assignee: "박서연",
      status: "대기",
      progress: 0,
    },
    {
      id: "SL-2403",
      aircraft: "HL8217",
      model: "A320",
      zone: "랜딩기어",
      title: "랜딩기어 외관 기록",
      assignee: "이준호",
      status: "대기",
      progress: 0,
    },
  ],
  records: [],
  events: [],
});
export function transition(state, action) {
  const task = state.tasks.find((t) => t.id === action.taskId);
  if (!task) throw Error("작업을 찾을 수 없습니다.");
  if (action.type === "submit") {
    if (
      typeof action.note !== "string" ||
      !action.note.trim() ||
      action.note.length > 10000
    )
      throw Error("기록을 1~10000자로 입력하세요.");
    if (
      typeof action.requestId !== "string" ||
      !action.requestId ||
      action.requestId.length > 100
    )
      throw Error("요청 식별자가 필요합니다.");
    if (!Array.isArray(action.media || []) || (action.media || []).length > 10)
      throw Error("첨부는 최대 10개입니다.");
    if (state.records.some((r) => r.requestId === action.requestId))
      return state;
    if (
      state.records.some(
        (r) => r.taskId === task.id && r.status === "검토 대기",
      )
    )
      throw Error("이미 검토 중인 기록이 있습니다.");
    state.records.unshift({
      id: crypto.randomUUID(),
      requestId: action.requestId,
      taskId: task.id,
      note: action.note,
      media: action.media || [],
      status: "검토 대기",
      createdAt: new Date().toISOString(),
      feedback: "",
    });
    task.status = "검토 대기";
    task.progress = 80;
  } else if (action.type === "review") {
    const record = state.records.find(
      (r) => r.id === action.recordId && r.taskId === task.id,
    );
    if (!record || record.status !== "검토 대기")
      throw Error("검토 대기 기록만 처리할 수 있습니다.");
    if (!["보완 요청", "검토 완료"].includes(action.decision))
      throw Error("잘못된 처리입니다.");
    if (action.feedback !== undefined && typeof action.feedback !== "string")
      throw Error("검토 의견은 문자열이어야 합니다.");
    if (action.decision === "보완 요청" && !action.feedback?.trim())
      throw Error("보완 내용을 입력하세요.");
    record.status = action.decision;
    record.feedback = (action.feedback || "").slice(0, 2000);
    task.status = action.decision;
    task.progress = action.decision === "검토 완료" ? 100 : 50;
  } else if (action.type === "assign") {
    if (!["김지훈", "박서연", "이준호"].includes(action.assignee))
      throw Error("담당자를 선택하세요.");
    task.assignee = action.assignee;
  } else throw Error("지원하지 않는 동작입니다.");
  state.revision++;
  state.events.unshift({
    id: crypto.randomUUID(),
    text: `${task.id} · ${action.type === "assign" ? "담당자 변경" : task.status}`,
    time: new Date().toISOString(),
  });
  state.events = state.events.slice(0, 30);
  return state;
}
